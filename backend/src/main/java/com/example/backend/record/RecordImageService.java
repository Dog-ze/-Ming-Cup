package com.example.backend.record;

import com.example.backend.common.BizException;
import com.example.backend.common.ImageContentValidator;
import com.example.backend.entity.UploadFile;
import com.example.backend.record.vo.RecordImageUploadVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 上传即记录所有者并预占配额；暂存校验通过、原子发布并激活后才向前端返回 URL。
 * 任何未完成路径都保留可核对状态，并且只在磁盘文件确认不存在后释放配额。
 */
@Slf4j
@Service
public class RecordImageService {
    private static final Map<String, String> IMAGE_EXTENSIONS = Map.of(
            "image/jpeg", "jpg",
            "image/png", "png",
            "image/webp", "webp"
    );

    private final RecordImageProperties properties;
    private final RecordImageStorage storage;
    private final UploadFileTxService fileTransactions;

    public RecordImageService(
            RecordImageProperties properties,
            RecordImageStorage storage,
            UploadFileTxService fileTransactions
    ) {
        this.properties = properties;
        this.storage = storage;
        this.fileTransactions = fileTransactions;
    }

    /**
     * 校验并保存一张照片。所有者只来自当前登录用户，不接收客户端指定的路径或文件名。
     */
    public RecordImageUploadVO store(MultipartFile file, Long ownerUserId) {
        if (ownerUserId == null) {
            throw new BizException(401, "请先登录后再上传图片");
        }
        if (file == null || file.isEmpty()) {
            throw new BizException(400, "请选择一张图片");
        }
        if (file.getSize() > properties.getMaxFileSizeBytes()) {
            throw new BizException(400, "单张图片不能超过 5MB");
        }

        String contentType = file.getContentType();
        String extension = contentType == null ? null
                : IMAGE_EXTENSIONS.get(contentType.toLowerCase(Locale.ROOT));
        if (extension == null) {
            throw new BizException(400, "只能上传 JPG、PNG 或 WebP 图片");
        }

        String storageName = UUID.randomUUID() + "." + extension;
        RecordImageStorage.StagedImage staged;
        try {
            try (InputStream inputStream = file.getInputStream()) {
                staged = storage.writeStaging(inputStream);
            }
        } catch (IOException exception) {
            log.error("记录图片暂存写入失败，owner={}，未预占配额", ownerUserId, exception);
            throw new BizException(500, "图片保存失败，请稍后重试");
        }
        try {
            validateStaged(staged, extension);
        } catch (RuntimeException | IOException exception) {
            storage.deleteQuietly(staged.path());
            if (exception instanceof BizException bizException) throw bizException;
            log.error("记录图片暂存读取失败，owner={}，未预占配额", ownerUserId, exception);
            throw new BizException(500, "图片保存失败，请稍后重试");
        }

        UploadFile reserved;
        try {
            reserved = fileTransactions.reserve(
                    ownerUserId, staged.sizeBytes(), storageName, extension, contentType);
        } catch (RuntimeException exception) {
            storage.deleteQuietly(staged.path());
            if (exception instanceof BizException bizException) throw bizException;
            log.error("记录图片预占登记失败，owner={}，stagedSize={}", ownerUserId, staged.sizeBytes(), exception);
            throw new BizException(500, "图片保存失败，请稍后重试");
        }

        try {
            storage.publish(staged.path(), storageName);
        } catch (IOException exception) {
            storage.deleteQuietly(staged.path());
            // 移动结果不明时先核对目标：目标存在就不能结算配额，交给预占超时回收。
            if (!storage.existsPublished(storageName)) {
                releaseQuietly(reserved, ownerUserId, "文件发布失败");
            }
            log.error("记录图片发布失败，fileId={}，owner={}，storageName={}",
                    reserved.getId(), ownerUserId, storageName, exception);
            throw new BizException(500, "图片保存失败，请稍后重试");
        }

        try {
            fileTransactions.activate(reserved.getId(), ownerUserId);
        } catch (RuntimeException exception) {
            boolean removed = false;
            try {
                storage.deletePublished(storageName);
                removed = true;
            } catch (IOException deleteFailure) {
                log.error("记录图片激活失败且最终文件删除失败，保持预占待回收 fileId={}，owner={}",
                        reserved.getId(), ownerUserId, deleteFailure);
            }
            if (removed) {
                releaseQuietly(reserved, ownerUserId, "文件激活失败");
            }
            log.error("记录图片激活失败，fileId={}，owner={}，文件已清理={}",
                    reserved.getId(), ownerUserId, removed, exception);
            throw new BizException(500, "图片上传未完成，请重新上传");
        }
        return new RecordImageUploadVO(RecordImageUrls.uploadUrl(reserved, properties.isPrivateAccess()));
    }

    private void validateStaged(RecordImageStorage.StagedImage staged, String extension) throws IOException {
        if (staged.sizeBytes() <= 0) {
            throw new BizException(400, "图片内容为空");
        }
        if (staged.sizeBytes() > properties.getMaxFileSizeBytes()) {
            throw new BizException(400, "单张图片不能超过 5MB");
        }
        try (InputStream inputStream = Files.newInputStream(staged.path())) {
            ImageContentValidator.validate(inputStream, extension);
        }
    }

    private void releaseQuietly(UploadFile reserved, Long ownerUserId, String reason) {
        try {
            fileTransactions.markFailedAndRelease(reserved.getId(), ownerUserId);
        } catch (RuntimeException exception) {
            // 释放事务失败时 RESERVED 行仍在，UploadCleanupJob 会再次核对文件后结算。
            log.error("{}，配额释放失败，留给延迟回收 fileId={}，owner={}",
                    reason, reserved.getId(), ownerUserId, exception);
        }
    }
}
