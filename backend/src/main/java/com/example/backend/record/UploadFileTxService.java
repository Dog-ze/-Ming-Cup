package com.example.backend.record;

import com.example.backend.common.BizException;
import com.example.backend.entity.UploadFile;
import com.example.backend.mapper.UploadFileMapper;
import com.example.backend.mapper.UploadQuotaMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 上传文件的短事务边界。每个状态转换都是条件更新，并以返回行数裁决，
 * 不把文件 IO 放进持有数据库锁的长事务内。
 */
@Service
public class UploadFileTxService {
    private final UploadFileMapper fileMapper;
    private final UploadQuotaMapper quotaMapper;
    private final RecordImageProperties properties;
    private final TransactionTemplate transaction;

    public UploadFileTxService(
            UploadFileMapper fileMapper,
            UploadQuotaMapper quotaMapper,
            RecordImageProperties properties,
            PlatformTransactionManager transactionManager
    ) {
        this.fileMapper = fileMapper;
        this.quotaMapper = quotaMapper;
        this.properties = properties;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
    }

    /** 配额预占与 RESERVED 行写入在同一事务；任意一步失败一起回滚。 */
    public UploadFile reserve(
            Long ownerUserId,
            long sizeBytes,
            String storageName,
            String extension,
            String contentType
    ) {
        if (ownerUserId == null) throw new BizException(401, "请先登录后再上传图片");
        if (sizeBytes <= 0) throw new BizException(400, "图片内容为空");
        UploadFile reserved = transaction.execute(status -> {
            LocalDateTime now = LocalDateTime.now();
            quotaMapper.ensureAccount(ownerUserId);
            // 必须先执行带条件的原子 UPDATE；不存在“先 SELECT 总量、再写回”的竞态窗口。
            if (quotaMapper.reserve(ownerUserId, sizeBytes, properties.getMaxQuotaBytes(), now) != 1) {
                throw new BizException(400, "图片存储空间不足，请删除部分不再使用的记录照片");
            }
            UploadFile file = new UploadFile();
            file.setOwnerUserId(ownerUserId);
            file.setStorageName(storageName);
            file.setExtension(extension);
            file.setContentType(contentType);
            file.setSizeBytes(sizeBytes);
            file.setStatus(UploadFile.RESERVED);
            file.setCreatedAt(now);
            file.setUpdatedAt(now);
            file.setCleanupAttempts(0);
            if (fileMapper.insert(file) != 1 || file.getId() == null) {
                throw new IllegalStateException("上传文件台账写入失败");
            }
            return file;
        });
        return Objects.requireNonNull(reserved, "预占事务未返回文件记录");
    }

    /** 只有仍属于该用户的 RESERVED 行可以转为 ACTIVE。 */
    public void activate(Long fileId, Long ownerUserId) {
        Boolean activated = transaction.execute(status -> {
            int changed = fileMapper.activateReserved(fileId, ownerUserId, LocalDateTime.now());
            if (changed != 1) {
                throw new BizException(409, "图片上传状态已失效，请重新上传");
            }
            return true;
        });
        if (!Boolean.TRUE.equals(activated)) {
            throw new IllegalStateException("图片激活事务未完成");
        }
    }

    /**
     * 仅在确认最终文件已删除（或尚未发布）后调用。先把 RESERVED 条件更新为 FAILED，
     * 只有赢得更新的调用才释放配额，因此重复调用不会重复扣减。
     */
    public boolean markFailedAndRelease(Long fileId, Long ownerUserId) {
        Boolean changed = transaction.execute(status -> {
            LocalDateTime now = LocalDateTime.now();
            if (fileMapper.failReserved(fileId, ownerUserId, now) != 1) {
                return false;
            }
            UploadFile failed = fileMapper.selectById(fileId);
            if (failed == null || failed.getSizeBytes() == null) {
                throw new IllegalStateException("文件失败记录丢失，无法结算配额");
            }
            if (quotaMapper.release(ownerUserId, failed.getSizeBytes(), now) != 1) {
                // 抛错使 FAILED 更新一起回滚；RESERVED 留给延迟回收继续核对与结算。
                throw new IllegalStateException("配额账户缺失或已用配额不足，无法结算失败上传");
            }
            return true;
        });
        return Boolean.TRUE.equals(changed);
    }
}
