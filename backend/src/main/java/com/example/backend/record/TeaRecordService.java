package com.example.backend.record;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.example.backend.common.BizException;
import com.example.backend.entity.TeaRecord;
import com.example.backend.entity.UploadFile;
import com.example.backend.mapper.UploadFileMapper;
import com.example.backend.mapper.UploadFileReferenceMapper;
import com.example.backend.mapper.TeaRecordMapper;
import com.example.backend.point.PointService;
import com.example.backend.record.dto.TeaRecordSaveRequest;
import com.example.backend.record.vo.PageVO;
import com.example.backend.record.vo.TeaRecordVO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class TeaRecordService {
    public static final int OPERATION_CONFLICT = 409;

    private final TeaRecordMapper teaRecordMapper;
    private final ObjectMapper objectMapper;
    private final PointService pointService;
    private final UploadFileMapper uploadFileMapper;
    private final UploadFileReferenceMapper uploadFileReferenceMapper;
    private final TransactionTemplate insertTransaction;
    private final TransactionTemplate committedLookupTransaction;

    @Autowired
    public TeaRecordService(
            TeaRecordMapper teaRecordMapper,
            ObjectMapper objectMapper,
            PointService pointService,
            UploadFileMapper uploadFileMapper,
            UploadFileReferenceMapper uploadFileReferenceMapper,
            PlatformTransactionManager transactionManager
    ) {
        this.teaRecordMapper = teaRecordMapper;
        this.objectMapper = objectMapper;
        this.pointService = pointService;
        this.uploadFileMapper = uploadFileMapper;
        this.uploadFileReferenceMapper = uploadFileReferenceMapper;
        this.insertTransaction = newRequiresNewTransaction(transactionManager);
        this.committedLookupTransaction = newRequiresNewTransaction(transactionManager);
        this.committedLookupTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.committedLookupTransaction.setReadOnly(true);
    }

    private static TransactionTemplate newRequiresNewTransaction(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    /**
     * 新增一条品茶记录。
     * operationId 为空时兼容旧客户端，不做幂等去重；
     * 非空时同一用户、同一标识最多创建一条记录。
     */
    public TeaRecordVO create(Long userId, TeaRecordSaveRequest request) {
        String operationId = request.operationId();
        if (operationId == null) {
            return insertNewRecord(userId, request);
        }

        // 先查已提交记录：响应丢失后的重试通常直接走这里。
        TeaRecord existing = findCommittedOperation(userId, operationId);
        if (existing != null) {
            return replay(existing, request);
        }

        try {
            return insertNewRecord(userId, request);
        } catch (DuplicateKeyException duplicate) {
            // 插入事务已经回滚。必须在新事务里按当前用户读取，才能看到并发赢家已提交的数据。
            TeaRecord committed = findCommittedOperation(userId, operationId);
            if (committed == null) {
                // 不是可确认的同一操作冲突，不能吞掉唯一键异常。
                throw duplicate;
            }
            return replay(committed, request);
        }
    }

    /**
     * 首次真正插入。记录和奖励在同一个 REQUIRES_NEW 事务中。
     */
    private TeaRecordVO insertNewRecord(Long userId, TeaRecordSaveRequest request) {
        TeaRecordVO result = insertTransaction.execute(status -> {
            LocalDateTime now = LocalDateTime.now();
            // 先锁文件行并核对当前所有者与 ACTIVE，再插记录。Cleanup 同时认领会等待此锁，
            // 提交后能看到新引用；若清理先认领成 DELETE_PENDING，这里会拒绝绑定。
            List<Long> managedFileIds = lockAndVerifyManagedFiles(userId, request.images());
            TeaRecord entity = new TeaRecord();
            entity.setUserId(userId);
            // 只在创建路径写入幂等标识。
            entity.setOperationId(request.operationId());
            copyRequest(request, entity);
            if (entity.getOperationId() != null) {
                entity.setCreationFingerprint(creationFingerprint(entity, request.images()));
            }

            if (teaRecordMapper.insert(entity) != 1) {
                throw new IllegalStateException("品茶记录写入失败");
            }
            bindImages(userId, entity.getId(), managedFileIds, now);
            if (pointService != null) {
                pointService.rewardDailyTeaRecord(userId, entity.getId());
            }
            return TeaRecordVO.from(entity, objectMapper);
        });
        return Objects.requireNonNull(result, "品茶记录写入事务未返回结果");
    }

    /**
     * 独立的新事务，READ_COMMITTED，只读已提交数据。
     */
    private TeaRecord findCommittedOperation(Long userId, String operationId) {
        return committedLookupTransaction.execute(status ->
                teaRecordMapper.selectByUserIdAndOperationId(userId, operationId));
    }

    /**
     * 比较首次创建内容，成功时返回同一记录的当前版本。
     */
    private TeaRecordVO replay(TeaRecord existing, TeaRecordSaveRequest request) {
        byte[] originalFingerprint = existing.getCreationFingerprint();
        if (originalFingerprint == null) {
            // V15 之前的记录没有首次请求证据，延续按最后可知内容比较的行为。
            originalFingerprint = fingerprintStoredContent(existing);
        }
        TeaRecord submitted = new TeaRecord();
        copyRequest(request, submitted);
        if (originalFingerprint == null
                || !Arrays.equals(originalFingerprint, creationFingerprint(submitted, request.images()))) {
            throw new BizException(OPERATION_CONFLICT, "同一提交标识已用于另一条内容不同的品茶记录");
        }
        return TeaRecordVO.from(existing, objectMapper);
    }

    private byte[] creationFingerprint(TeaRecord record, List<String> images) {
        BigDecimal price = record.getPrice();
        // 数组字段顺序是持久化格式，价格用规范化字符串统一 12.50 和 12.5。
        List<Object> content = Arrays.asList(
                record.getTeaName(), record.getCategory(), record.getBrand(), record.getAcquisitionMethod(),
                price == null ? null : price.stripTrailingZeros().toPlainString(),
                record.getBrewTemp(), record.getRating(), record.getComment(), images == null ? List.of() : images
        );
        try {
            return MessageDigest.getInstance("SHA-256").digest(objectMapper.writeValueAsBytes(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("无法计算品茶记录创建指纹", exception);
        }
    }

    private byte[] fingerprintStoredContent(TeaRecord record) {
        String images = record.getImages();
        if (images == null || images.isBlank()) return creationFingerprint(record, List.of());
        try {
            List<String> storedImages = objectMapper.readValue(images, new TypeReference<List<String>>() { });
            return storedImages == null ? null : creationFingerprint(record, storedImages);
        } catch (JacksonException exception) {
            // 无法确认旧数据时，不把它当成已知的创建内容。
            return null;
        }
    }

    /**
     * 分页查询某个用户自己的品茶记录。
     */
    @Transactional(readOnly = true)
    public PageVO<TeaRecordVO> list(Long userId, long page, long pageSize) {
        Page<TeaRecord> result = teaRecordMapper.selectPage(
                Page.of(page, pageSize),
                new LambdaQueryWrapper<TeaRecord>()
                        .eq(TeaRecord::getUserId, userId)
                        .orderByDesc(TeaRecord::getCreatedAt)
                        .orderByDesc(TeaRecord::getId)
        );
        List<TeaRecordVO> records = result.getRecords().stream()
                .map(item -> TeaRecordVO.from(item, objectMapper))
                .toList();
        return new PageVO<>(records, page, pageSize, result.getTotal());
    }

    /**
     * 获取某条品茶记录的详情。
     */
    @Transactional(readOnly = true)
    public TeaRecordVO getDetail(Long userId, Long id) {
        return TeaRecordVO.from(getOwnedRecord(userId, id), objectMapper);
    }

    /**
     * 更新某条品茶记录。operationId 是创建幂等标识，编辑不得改写。
     */
    @Transactional
    public TeaRecordVO update(Long userId, Long id, TeaRecordSaveRequest request) {
        TeaRecord entity = lockOwnedRecord(userId, id);
        byte[] legacyFingerprint = entity.getOperationId() != null && entity.getCreationFingerprint() == null
                ? fingerprintStoredContent(entity) : null;
        LocalDateTime now = LocalDateTime.now();
        List<Long> oldFileIds = new ArrayList<>(uploadFileReferenceMapper.selectFileIdsByRecordId(id));
        List<Long> newFileIds = lockAndVerifyManagedFiles(userId, request.images());

        Set<Long> oldSet = new HashSet<>(oldFileIds);
        Set<Long> newSet = new HashSet<>(newFileIds);
        for (Long oldFileId : oldFileIds) {
            if (!newSet.contains(oldFileId)) {
                uploadFileReferenceMapper.delete(id, oldFileId);
            }
        }
        for (Long newFileId : newFileIds) {
            if (!oldSet.contains(newFileId)) {
                uploadFileReferenceMapper.insert(newFileId, id, now);
            }
        }
        // 新绑定续期；被移除的旧文件也从现在起计算宽限期，避免保存完立刻成为过期候选。
        Set<Long> affected = new LinkedHashSet<>(oldFileIds);
        affected.addAll(newFileIds);
        if (!affected.isEmpty()) {
            int touched = uploadFileMapper.touchActiveByIds(userId, new ArrayList<>(affected), now);
            if (touched != affected.size()) {
                throw new BizException(400, "图片无效、无权使用或已过期，请重新上传");
            }
        }
        copyRequest(request, entity);
        if (updateRecord(entity, legacyFingerprint) != 1) {
            throw new IllegalStateException("更新品茶记录失败");
        }
        return TeaRecordVO.from(entity, objectMapper);
    }

    private int updateRecord(TeaRecord entity, byte[] legacyFingerprint) {
        return teaRecordMapper.update(null, new LambdaUpdateWrapper<TeaRecord>()
                .eq(TeaRecord::getId, entity.getId())
                .set(TeaRecord::getTeaName, entity.getTeaName())
                .set(TeaRecord::getCategory, entity.getCategory())
                .set(TeaRecord::getBrand, entity.getBrand())
                .set(TeaRecord::getAcquisitionMethod, entity.getAcquisitionMethod())
                .set(TeaRecord::getPrice, entity.getPrice())
                .set(TeaRecord::getBrewTemp, entity.getBrewTemp())
                .set(TeaRecord::getRating, entity.getRating())
                .set(TeaRecord::getComment, entity.getComment())
                .set(TeaRecord::getImages, entity.getImages())
                // 旧记录首次编辑时保留修改前的可知内容。新记录的创建指纹始终原样保留。
                .set(legacyFingerprint != null, TeaRecord::getCreationFingerprint, legacyFingerprint));
    }

    /**
     * 删除某条品茶记录。
     */
    @Transactional
    public boolean delete(Long userId, Long id) {
        TeaRecord entity = lockOwnedRecord(userId, id);
        LocalDateTime now = LocalDateTime.now();
        List<Long> removedFileIds = new ArrayList<>(uploadFileReferenceMapper.selectFileIdsByRecordId(id));
        // 先删引用再删记录，整个过程与并发编辑共用记录行锁；不直接删除磁盘文件。
        uploadFileReferenceMapper.deleteByRecordId(entity.getId());
        if (teaRecordMapper.deleteById(entity.getId()) != 1) {
            // 返回 false 也不能让已删引用被提交，因此用异常触发整个事务回滚。
            throw new IllegalStateException("删除品茶记录失败");
        }
        // 解除引用也从删除时重新计算宽限期，不能在原更新时间已过期时立即清理。
        if (!removedFileIds.isEmpty()) {
            if (uploadFileMapper.touchActiveByIds(userId, removedFileIds, now) != removedFileIds.size()) {
                throw new IllegalStateException("图片台账状态异常，无法解除引用");
            }
        }
        return true;
    }

    /**
     * 只对形如受管服务端文件名的 URL 查询台账。没有 upload_file 行的历史路径/外链
     * 视为 legacy：保留字符串，不认领、不计配额、不回收，也不为新记录捏造引用。
     * 台账中已存在但非本人、非 ACTIVE 的行必须拒绝，不能借 URL 引用他人或被清理的图片。
     */
    private List<Long> lockAndVerifyManagedFiles(Long userId, List<String> images) {
        if (images == null || images.isEmpty()) return List.of();
        LinkedHashSet<String> storageNames = new LinkedHashSet<>();
        for (String image : images) {
            String storageName = RecordImageUrls.storageName(image);
            if (storageName != null) storageNames.add(storageName);
        }
        if (storageNames.isEmpty()) return List.of();

        List<UploadFile> locked = uploadFileMapper.lockForBinding(new ArrayList<>(storageNames));
        Map<String, UploadFile> byName = locked == null ? Map.of()
                : locked.stream().collect(Collectors.toMap(UploadFile::getStorageName, Function.identity()));
        List<Long> fileIds = new ArrayList<>();
        for (String storageName : storageNames) {
            UploadFile file = byName.get(storageName);
            if (file == null) continue;
            if (!Objects.equals(userId, file.getOwnerUserId())
                    || !UploadFile.ACTIVE.equals(file.getStatus())) {
                throw new BizException(400, "图片无效、无权使用或已过期，请重新上传");
            }
            fileIds.add(file.getId());
        }
        return fileIds;
    }

    private void bindImages(Long userId, Long recordId, List<Long> fileIds, LocalDateTime now) {
        if (fileIds.isEmpty()) return;
        for (Long fileId : fileIds) {
            uploadFileReferenceMapper.insert(fileId, recordId, now);
        }
        if (uploadFileMapper.touchActiveByIds(userId, fileIds, now) != fileIds.size()) {
            // 条件没有全部命中意味着图片已不处于可绑定状态；抛错使记录与引用一起回滚。
            throw new BizException(400, "图片无效、无权使用或已过期，请重新上传");
        }
    }

    /** 编辑/删除专用：先锁当前用户的记录；不是自己的记录仍然返回 403。 */
    private TeaRecord lockOwnedRecord(Long userId, Long id) {
        TeaRecord entity = teaRecordMapper.selectOwnedByIdForUpdate(userId, id);
        if (entity != null) return entity;
        if (teaRecordMapper.selectById(id) == null) {
            throw new BizException(404, "品茶记录不存在");
        }
        throw new BizException(403, "无权操作该品茶记录");
    }

    /**
     * 获取某条品茶记录，并检查是否属于当前用户。
     */
    private TeaRecord getOwnedRecord(Long userId, Long id) {
        TeaRecord entity = teaRecordMapper.selectOne(
                new LambdaQueryWrapper<TeaRecord>()
                        .eq(TeaRecord::getId, id)
                        .eq(TeaRecord::getUserId, userId)
        );
        if (entity != null) return entity;

        if (teaRecordMapper.selectById(id) == null) {
            throw new BizException(404, "品茶记录不存在");
        }
        throw new BizException(403, "无权操作该品茶记录");
    }

    /**
     * 将请求对象的字段复制到实体对象中。故意不复制 operationId。
     */
    private void copyRequest(TeaRecordSaveRequest request, TeaRecord entity) {
        entity.setTeaName(request.teaName().trim());
        entity.setCategory(request.category());
        entity.setBrand(blankToNull(request.brand()));
        entity.setAcquisitionMethod(request.acquisitionMethod());
        entity.setPrice(request.price());
        entity.setBrewTemp(request.brewTemp());
        entity.setRating(request.rating());
        entity.setComment(blankToNull(request.comment()));
        entity.setImages(toJson(request.images()));
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String toJson(List<String> images) {
        if (images == null || images.isEmpty()) return null;
        try {
            return objectMapper.writeValueAsString(images);
        } catch (JacksonException exception) {
            throw new BizException(400, "图片地址格式不正确");
        }
    }
}
