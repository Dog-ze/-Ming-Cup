package com.example.backend.record;

import com.example.backend.common.BizException;
import com.example.backend.entity.UploadFile;
import com.example.backend.mapper.UploadFileMapper;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 私有访问模式使用的鉴权入口：只允许文件所有者读取 ACTIVE 的受管图片。
 * 旧外链、历史未认领文件和已进入清理流程的文件都不会从这里暴露。
 */
@Service
public class RecordImageAccessService {
    private final UploadFileMapper fileMapper;
    private final RecordImageStorage storage;

    public RecordImageAccessService(UploadFileMapper fileMapper, RecordImageStorage storage) {
        this.fileMapper = fileMapper;
        this.storage = storage;
    }

    public ImageContent open(Long currentUserId, String storageName) {
        if (currentUserId == null) {
            throw new BizException(401, "请先登录后再查看图片");
        }
        String normalized;
        try {
            normalized = RecordImageUrls.validStorageName(storageName);
        } catch (IllegalArgumentException exception) {
            throw new BizException(404, "图片不存在");
        }
        UploadFile file = fileMapper.selectByStorageName(normalized);
        // 不区分不存在、非本人和非 ACTIVE，避免把其他用户的文件状态暴露给调用方。
        if (file == null || !currentUserId.equals(file.getOwnerUserId())
                || !UploadFile.ACTIVE.equals(file.getStatus())) {
            throw new BizException(404, "图片不存在");
        }
        try {
            Path path = storage.recordPath(file.getStorageName());
            if (!Files.isRegularFile(path)) {
                throw new BizException(404, "图片不存在");
            }
            return new ImageContent(file.getContentType(), file.getSizeBytes(), new FileSystemResource(path));
        } catch (IllegalArgumentException exception) {
            throw new BizException(404, "图片不存在");
        }
    }

    public record ImageContent(String contentType, long sizeBytes, Resource resource) {
    }
}
