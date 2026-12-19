package com.example.backend.record;

import com.example.backend.entity.UploadFile;
import com.example.backend.mapper.UploadFileMapper;
import com.example.backend.mapper.UploadFileReferenceMapper;
import com.example.backend.mapper.UploadQuotaMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 记录图片的延迟回收。预演只读；正式执行分三段：
 * 1. 短事务内锁文件、确认无引用并条件改成 DELETE_PENDING；
 * 2. 事务外只删除受控 records 目录中由数据库服务端标识拼出的路径；
 * 3. 新事务内再次确认状态，DELETED 与配额释放同事务提交。
 *
 * 删除失败、路径校验失败或数据库结果不明时保留 DELETE_PENDING，等待重试。
 * 绝不扫描 records 目录来推断“无主”并删除；没有台账的历史文件保持原样。
 */
@Slf4j
@Service
public class UploadCleanupService {
    private final RecordImageProperties properties;
    private final RecordImageStorage storage;
    private final UploadFileMapper uploadFileMapper;
    private final UploadFileReferenceMapper referenceMapper;
    private final UploadQuotaMapper quotaMapper;
    private final TransactionTemplate transaction;

    public UploadCleanupService(
            RecordImageProperties properties,
            RecordImageStorage storage,
            UploadFileMapper uploadFileMapper,
            UploadFileReferenceMapper referenceMapper,
            UploadQuotaMapper quotaMapper,
            PlatformTransactionManager transactionManager
    ) {
        this.properties = properties;
        this.storage = storage;
        this.uploadFileMapper = uploadFileMapper;
        this.referenceMapper = referenceMapper;
        this.quotaMapper = quotaMapper;
        this.transaction = new TransactionTemplate(transactionManager);
        // 认领、恢复、结算都在独立的 READ_COMMITTED 事务中做“当前读”，
        // 避免可重复读快照看不到并发绑定刚提交的引用。
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /** 只读预演：列出候选文件与将执行的动作，不更新状态、不删除任何文件。 */
    public UploadCleanupReport preview() {
        LocalDateTime now = LocalDateTime.now();
        return buildPreview(now);
    }

    /**
     * Job 入口。关闭 cleanupEnabled 时不运行正式清理；打开后按 cleanupDryRun 决定是否仅预演。
     */
    public UploadCleanupReport cleanupOnce() {
        if (!properties.isCleanupEnabled()) {
            throw new IllegalStateException("记录图片清理未启用");
        }
        if (properties.isCleanupDryRun()) {
            return preview();
        }
        return execute();
    }

    private UploadCleanupReport buildPreview(LocalDateTime now) {
        int batch = Math.max(1, properties.getCleanupBatchSize());
        LocalDateTime activeCutoff = now.minus(properties.getOrphanRetention());
        LocalDateTime reservedCutoff = now.minus(properties.getReservationTimeout());
        LocalDateTime retryCutoff = now.minus(properties.getCleanupRetryDelay());

        List<UploadCleanupCandidate> candidates = new ArrayList<>();
        for (UploadFile file : uploadFileMapper.selectStaleActive(activeCutoff, batch)) {
            long refs = referenceMapper.countByFileId(file.getId());
            candidates.add(new UploadCleanupCandidate(file.getId(), file.getOwnerUserId(), file.getStorageName(),
                    file.getStatus(), file.getSizeBytes(), refs, refs == 0 ? "DELETE" : "SKIP_REFERENCED"));
        }
        for (UploadFile file : uploadFileMapper.selectStaleReserved(reservedCutoff, batch)) {
            long refs = referenceMapper.countByFileId(file.getId());
            candidates.add(new UploadCleanupCandidate(file.getId(), file.getOwnerUserId(), file.getStorageName(),
                    file.getStatus(), file.getSizeBytes(), refs, refs == 0 ? "DELETE" : "SKIP_REFERENCED"));
        }
        for (UploadFile file : uploadFileMapper.selectRetryablePending(retryCutoff, batch)) {
            long refs = referenceMapper.countByFileId(file.getId());
            candidates.add(new UploadCleanupCandidate(file.getId(), file.getOwnerUserId(), file.getStorageName(),
                    file.getStatus(), file.getSizeBytes(), refs, refs > 0 ? "RESTORE_ACTIVE" : "DELETE"));
        }
        return new UploadCleanupReport(true, now, List.copyOf(candidates), listStaleStaging(now),
                List.of(), 0, 0, 0);
    }

    private UploadCleanupReport execute() {
        LocalDateTime now = LocalDateTime.now();
        int batch = Math.max(1, properties.getCleanupBatchSize());
        LocalDateTime activeCutoff = now.minus(properties.getOrphanRetention());
        LocalDateTime reservedCutoff = now.minus(properties.getReservationTimeout());
        LocalDateTime retryCutoff = now.minus(properties.getCleanupRetryDelay());

        // 每个文件都由独立事务二次核对当前状态，降低多实例同时清理的干扰；批量只是候选上限。
        Map<Long, UploadFile> candidates = new LinkedHashMap<>();
        for (UploadFile file : uploadFileMapper.selectStaleActive(activeCutoff, batch)) candidates.put(file.getId(), file);
        for (UploadFile file : uploadFileMapper.selectStaleReserved(reservedCutoff, batch)) candidates.put(file.getId(), file);
        for (UploadFile file : uploadFileMapper.selectRetryablePending(retryCutoff, batch)) candidates.put(file.getId(), file);

        List<UploadCleanupCandidate> processed = new ArrayList<>();
        List<String> restored = new ArrayList<>();
        List<String> deleted = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (String staging : listStaleStaging(now)) {
            Path path = storage.stagingDirectory().resolve(staging).normalize();
            if (!path.getParent().equals(storage.stagingDirectory())) {
                failed.add(staging + ": 路径不在 staging 目录");
                continue;
            }
            try {
                // 这里只删除受控 staging 目录下按前缀筛查出的临时分片，它们从未成为可用文件。
                if (Files.deleteIfExists(path)) deleted.add("STAGING:" + staging);
            } catch (IOException exception) {
                log.warn("记录图片临时分片删除失败，保留待下次重试 path={}", staging, exception);
                failed.add("STAGING:" + staging);
            }
        }

        for (UploadFile candidate : candidates.values()) {
            try {
                ClaimResult claim = claim(candidate, now, activeCutoff, reservedCutoff, retryCutoff);
                if (claim.outcome() == Outcome.RESTORED) {
                    restored.add(claim.candidate().key());
                    processed.add(claim.candidate());
                    continue;
                }
                if (claim.outcome() != Outcome.CLAIMED) {
                    if (claim.candidate() != null) processed.add(claim.candidate());
                    continue;
                }

                UploadFile locked = claim.file();
                try {
                    // 路径只能来自数据库 storage_name，且 storage.recordPath 会再次严格校验 UUID.ext。
                    storage.deletePublished(locked.getStorageName());
                } catch (IOException | RuntimeException exception) {
                    // 删除失败或路径不合法：状态保持 DELETE_PENDING，稍后重试；绝不先结算配额。
                    log.warn("记录图片文件删除失败，保持待回收 fileId={}，owner={}",
                            locked.getId(), locked.getOwnerUserId(), exception);
                    failed.add("FILE:" + locked.getId());
                    processed.add(claim.candidate());
                    continue;
                }

                try {
                    Boolean finalized = finalizeDeletion(locked, now);
                    if (Boolean.TRUE.equals(finalized)) {
                        deleted.add("FILE:" + locked.getId());
                    } else {
                        failed.add("FILE:" + locked.getId());
                    }
                } catch (RuntimeException exception) {
                    // 文件已删但状态/配额事务未提交：仍为 PENDING，下次删除幂等，再次核对后结算。
                    log.error("记录图片已删除但结算失败，保持待回收 fileId={}，owner={}",
                            locked.getId(), locked.getOwnerUserId(), exception);
                    failed.add("FILE:" + locked.getId());
                }
                processed.add(claim.candidate());
            } catch (RuntimeException exception) {
                // 认领事务自身失败（如锁等待超时）；不接触文件，状态仍由数据库决定。
                log.error("记录图片清理认领失败，保留原状态 fileId={}", candidate.getId(), exception);
                failed.add("FILE:" + candidate.getId());
            }
        }

        return new UploadCleanupReport(false, now, List.copyOf(processed), listStaleStaging(now),
                List.copyOf(restored), deleted.size(), failed.size(), processed.size());
    }

    /**
     * 短事务内认领。先 SELECT ... FOR UPDATE 阻止绑定方同时修改，再核对引用和状态。
     * 已为 PENDING 且出现引用的旧异常行恢复 ACTIVE（文件没有删过），不进入删除流程。
     */
    private ClaimResult claim(
            UploadFile candidate,
            LocalDateTime now,
            LocalDateTime activeCutoff,
            LocalDateTime reservedCutoff,
            LocalDateTime retryCutoff
    ) {
        return transaction.execute(status -> {
            UploadFile current = uploadFileMapper.selectByIdForUpdate(candidate.getId());
            if (current == null) return ClaimResult.skipped(null);
            String expected = current.getStatus();
            LocalDateTime cutoff;
            if (UploadFile.ACTIVE.equals(expected)) {
                cutoff = activeCutoff;
            } else if (UploadFile.RESERVED.equals(expected)) {
                cutoff = reservedCutoff;
            } else if (UploadFile.DELETE_PENDING.equals(expected)) {
                cutoff = retryCutoff;
            } else {
                return ClaimResult.skipped(null);
            }
            if (current.getUpdatedAt() == null || current.getUpdatedAt().isAfter(cutoff)) {
                return ClaimResult.skipped(null);
            }

            long references = referenceMapper.countByFileId(current.getId());
            if (UploadFile.DELETE_PENDING.equals(expected) && references > 0) {
                int rows = uploadFileMapper.restoreFromPending(current.getId(), now);
                if (rows != 1) throw new IllegalStateException("恢复待回收图片失败");
                return new ClaimResult(Outcome.RESTORED, current, new UploadCleanupCandidate(
                        current.getId(), current.getOwnerUserId(), current.getStorageName(), expected,
                        current.getSizeBytes(), references, "RESTORE_ACTIVE"));
            }
            if (references > 0) {
                return new ClaimResult(Outcome.SKIPPED, current, new UploadCleanupCandidate(
                        current.getId(), current.getOwnerUserId(), current.getStorageName(), expected,
                        current.getSizeBytes(), references, "SKIP_REFERENCED"));
            }

            int claimed = uploadFileMapper.claim(current.getId(), expected, cutoff, now);
            if (claimed != 1) {
                // 持锁后条件仍不成立说明数据被并发改变（正常路径下不应发生）；不删文件。
                return new ClaimResult(Outcome.SKIPPED, null, new UploadCleanupCandidate(
                        current.getId(), current.getOwnerUserId(), current.getStorageName(), expected,
                        current.getSizeBytes(), references, "SKIP_CHANGED"));
            }
            UploadFile pending = new UploadFile();
            pending.setId(current.getId());
            pending.setOwnerUserId(current.getOwnerUserId());
            pending.setStorageName(current.getStorageName());
            pending.setSizeBytes(current.getSizeBytes());
            pending.setStatus(UploadFile.DELETE_PENDING);
            UploadCleanupCandidate result = new UploadCleanupCandidate(
                    pending.getId(), pending.getOwnerUserId(), pending.getStorageName(), expected,
                    pending.getSizeBytes(), references, "CLAIMED");
            return new ClaimResult(Outcome.CLAIMED, pending, result);
        });
    }

    /**
     * 删除成功后的独立结算事务。再次对行加锁并确认 PENDING、仍无引用后才 DELETED；
     * finalizeDeleted 的 CAS 是配额只释放一次的依据，release 失败则回滚状态保留重试。
     */
    private Boolean finalizeDeletion(UploadFile claimed, LocalDateTime now) {
        return transaction.execute(status -> {
            UploadFile current = uploadFileMapper.selectByIdForUpdate(claimed.getId());
            if (current == null || !UploadFile.DELETE_PENDING.equals(current.getStatus())) return false;
            if (referenceMapper.countByFileId(current.getId()) > 0) {
                // 正常绑定不可能在 PENDING 后新增引用。若遇到外部写入，文件已删也不能假装成功:
                // 保留 PENDING 与已占配额并报告失败，交人工核对，不能恢复成看似可用的 ACTIVE。
                throw new IllegalStateException("待回收文件出现了引用，需人工核对");
            }
            if (uploadFileMapper.finalizeDeleted(current.getId(), now) != 1) return false;
            if (quotaMapper.release(current.getOwnerUserId(), current.getSizeBytes(), now) != 1) {
                throw new IllegalStateException("图片配额账户缺失或已用配额不足，无法结算配额");
            }
            return true;
        });
    }

    private List<String> listStaleStaging(LocalDateTime now) {
        Path directory = storage.stagingDirectory();
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return List.of();
        Instant threshold = now.minus(properties.getReservationTimeout())
                .atZone(ZoneId.systemDefault()).toInstant();
        List<String> result = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "upload-*.part")) {
            for (Path path : stream) {
                if (path.getParent() == null || !path.getParent().equals(directory)) continue;
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue;
                try {
                    if (Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS)
                            .toInstant().isBefore(threshold)) {
                        result.add(path.getFileName().toString());
                    }
                } catch (IOException exception) {
                    log.warn("无法读取记录图片临时分片时间，暂不处理 path={}", path.getFileName(), exception);
                }
            }
        } catch (IOException exception) {
            log.warn("无法列出记录图片 staging 目录", exception);
        }
        result.sort(String::compareTo);
        return List.copyOf(result);
    }

    private enum Outcome { CLAIMED, RESTORED, SKIPPED }

    private record ClaimResult(Outcome outcome, UploadFile file, UploadCleanupCandidate candidate) {
        static ClaimResult skipped(UploadCleanupCandidate candidate) {
            return new ClaimResult(Outcome.SKIPPED, null, candidate);
        }
    }

    /** 清理报告只包含服务端标识，不含客户端 URL、堆栈或绝对磁盘路径。 */
    public record UploadCleanupReport(
            boolean dryRun,
            LocalDateTime sampledAt,
            List<UploadCleanupCandidate> candidates,
            List<String> staleStaging,
            List<String> restored,
            int deleted,
            int failed,
            int processed
    ) {
    }

    public record UploadCleanupCandidate(
            Long fileId,
            Long ownerUserId,
            String storageName,
            String previousStatus,
            Long sizeBytes,
            long references,
            String action
    ) {
        public String key() {
            return "FILE:" + fileId;
        }
    }
}
