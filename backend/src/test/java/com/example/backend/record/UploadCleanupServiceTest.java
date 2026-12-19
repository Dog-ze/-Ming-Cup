package com.example.backend.record;

import com.example.backend.entity.UploadFile;
import com.example.backend.mapper.UploadFileMapper;
import com.example.backend.mapper.UploadFileReferenceMapper;
import com.example.backend.mapper.UploadQuotaMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UploadCleanupServiceTest {
    @Mock
    private UploadFileMapper fileMapper;
    @Mock
    private UploadFileReferenceMapper referenceMapper;
    @Mock
    private UploadQuotaMapper quotaMapper;
    @TempDir
    Path tempDir;

    private RecordImageProperties properties;
    private RecordImageStorage storage;
    private UploadCleanupService service;

    @BeforeEach
    void setUp() {
        properties = new RecordImageProperties();
        properties.setRecordDirectory(tempDir.resolve("records").toString());
        properties.setStagingDirectory(tempDir.resolve("staging").toString());
        properties.setOrphanRetention(Duration.ofHours(24));
        properties.setReservationTimeout(Duration.ofMinutes(10));
        properties.setCleanupRetryDelay(Duration.ofHours(1));
        properties.setCleanupBatchSize(50);
        properties.setCleanupEnabled(true);
        properties.setCleanupDryRun(false);
        storage = new RecordImageStorage(properties);
        service = new UploadCleanupService(properties, storage, fileMapper, referenceMapper, quotaMapper,
                new TestTransactionManager());
    }

    @Test
    void previewOnlyListsCandidatesAndNeverChangesDbOrDisk() throws Exception {
        UploadFile orphan = oldFile(1L, "11111111-1111-4111-8111-111111111111.png", UploadFile.ACTIVE, 100);
        UploadFile referencedReserved = oldFile(
                2L, "22222222-2222-4222-8222-222222222222.png", UploadFile.RESERVED, 200);
        UploadFile pendingWithReference = oldFile(
                3L, "33333333-3333-4333-8333-333333333333.jpg", UploadFile.DELETE_PENDING, 300);
        Path orphanPath = writeRecord(orphan);
        Path reservedPath = writeRecord(referencedReserved);
        Path pendingPath = writeRecord(pendingWithReference);
        Path stalePart = Files.writeString(Files.createDirectories(storage.stagingDirectory()).resolve("upload-old.part"), "part");
        Files.setLastModifiedTime(stalePart, FileTime.fromMillis(System.currentTimeMillis() - 3600_000));
        Path unknownPart = Files.writeString(storage.stagingDirectory().resolve("manual.part"), "keep");
        Files.setLastModifiedTime(unknownPart, FileTime.fromMillis(System.currentTimeMillis() - 3600_000));

        when(fileMapper.selectStaleActive(any(), anyInt())).thenReturn(List.of(orphan));
        when(fileMapper.selectStaleReserved(any(), anyInt())).thenReturn(List.of(referencedReserved));
        when(fileMapper.selectRetryablePending(any(), anyInt())).thenReturn(List.of(pendingWithReference));
        when(referenceMapper.countByFileId(1L)).thenReturn(0L);
        when(referenceMapper.countByFileId(2L)).thenReturn(1L);
        when(referenceMapper.countByFileId(3L)).thenReturn(2L);

        UploadCleanupService.UploadCleanupReport report = service.preview();

        assertThat(report.dryRun()).isTrue();
        assertThat(report.deleted()).isZero();
        assertThat(report.candidates()).extracting(
                        UploadCleanupService.UploadCleanupCandidate::fileId,
                        UploadCleanupService.UploadCleanupCandidate::action)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(1L, "DELETE"),
                        org.assertj.core.groups.Tuple.tuple(2L, "SKIP_REFERENCED"),
                        org.assertj.core.groups.Tuple.tuple(3L, "RESTORE_ACTIVE"));
        assertThat(report.staleStaging()).containsExactly("upload-old.part");
        assertThat(List.of(orphanPath, reservedPath, pendingPath, stalePart, unknownPart)).allMatch(Files::exists);
        verify(fileMapper, never()).claim(anyLong(), anyString(), any(), any());
        verify(fileMapper, never()).selectByIdForUpdate(anyLong());
        verify(fileMapper, never()).finalizeDeleted(anyLong(), any());
        verify(fileMapper, never()).restoreFromPending(anyLong(), any());
        verify(quotaMapper, never()).release(anyLong(), anyLong(), any());
    }

    @Test
    void executeReclaimsExpiredUnreferencedActiveAndReservedFilesAfterFinalize() throws Exception {
        UploadFile active = oldFile(1L, "11111111-1111-4111-8111-111111111111.png", UploadFile.ACTIVE, 100);
        UploadFile reserved = oldFile(2L, "22222222-2222-4222-8222-222222222222.jpg", UploadFile.RESERVED, 200);
        Path activePath = writeRecord(active);
        Path reservedPath = writeRecord(reserved);
        when(fileMapper.selectStaleActive(any(), anyInt())).thenReturn(List.of(active));
        when(fileMapper.selectStaleReserved(any(), anyInt())).thenReturn(List.of(reserved));
        when(fileMapper.selectRetryablePending(any(), anyInt())).thenReturn(List.of());
        when(fileMapper.selectByIdForUpdate(1L)).thenReturn(active, asStatus(active, UploadFile.DELETE_PENDING));
        when(fileMapper.selectByIdForUpdate(2L)).thenReturn(reserved, asStatus(reserved, UploadFile.DELETE_PENDING));
        when(referenceMapper.countByFileId(anyLong())).thenReturn(0L);
        when(fileMapper.claim(anyLong(), anyString(), any(), any())).thenReturn(1);
        when(fileMapper.finalizeDeleted(anyLong(), any())).thenReturn(1);
        when(quotaMapper.release(anyLong(), anyLong(), any())).thenReturn(1);

        UploadCleanupService.UploadCleanupReport report = service.cleanupOnce();

        assertThat(report.dryRun()).isFalse();
        assertThat(report.deleted()).isEqualTo(2);
        assertThat(report.failed()).isZero();
        assertThat(report.processed()).isEqualTo(2);
        assertThat(activePath).doesNotExist();
        assertThat(reservedPath).doesNotExist();
        verify(fileMapper).claim(eq(1L), eq(UploadFile.ACTIVE), any(), any());
        verify(fileMapper).claim(eq(2L), eq(UploadFile.RESERVED), any(), any());
        verify(fileMapper).finalizeDeleted(eq(1L), any());
        verify(fileMapper).finalizeDeleted(eq(2L), any());
        verify(quotaMapper).release(eq(7L), eq(100L), any());
        verify(quotaMapper).release(eq(7L), eq(200L), any());
    }

    @Test
    void referenceCreatedBeforeClaimWinsAndWinningCleanerDoesNotDeleteTheFile() throws Exception {
        UploadFile candidate = oldFile(1L, "11111111-1111-4111-8111-111111111111.png", UploadFile.ACTIVE, 100);
        Path path = writeRecord(candidate);
        when(fileMapper.selectStaleActive(any(), anyInt())).thenReturn(List.of(candidate));
        when(fileMapper.selectStaleReserved(any(), anyInt())).thenReturn(List.of());
        when(fileMapper.selectRetryablePending(any(), anyInt())).thenReturn(List.of());
        when(fileMapper.selectByIdForUpdate(1L)).thenReturn(candidate);
        when(referenceMapper.countByFileId(1L)).thenReturn(1L);

        UploadCleanupService.UploadCleanupReport report = service.cleanupOnce();

        assertThat(report.deleted()).isZero();
        assertThat(report.failed()).isZero();
        assertThat(report.candidates()).singleElement().extracting(UploadCleanupService.UploadCleanupCandidate::action)
                .isEqualTo("SKIP_REFERENCED");
        assertThat(path).exists();
        verify(fileMapper, never()).claim(anyLong(), anyString(), any(), any());
        verify(fileMapper, never()).finalizeDeleted(anyLong(), any());
        verify(quotaMapper, never()).release(anyLong(), anyLong(), any());
    }

    @Test
    void pendingFileThatHasAReferenceIsRestoredInsteadOfDeletedOrSettled() throws Exception {
        UploadFile pending = oldFile(3L, "33333333-3333-4333-8333-333333333333.png", UploadFile.DELETE_PENDING, 100);
        Path path = writeRecord(pending);
        when(fileMapper.selectStaleActive(any(), anyInt())).thenReturn(List.of());
        when(fileMapper.selectStaleReserved(any(), anyInt())).thenReturn(List.of());
        when(fileMapper.selectRetryablePending(any(), anyInt())).thenReturn(List.of(pending));
        when(fileMapper.selectByIdForUpdate(3L)).thenReturn(pending);
        when(referenceMapper.countByFileId(3L)).thenReturn(1L);
        when(fileMapper.restoreFromPending(eq(3L), any())).thenReturn(1);

        UploadCleanupService.UploadCleanupReport report = service.cleanupOnce();

        assertThat(report.restored()).containsExactly("FILE:3");
        assertThat(report.deleted()).isZero();
        assertThat(report.failed()).isZero();
        assertThat(path).exists();
        verify(fileMapper).restoreFromPending(eq(3L), any());
        verify(fileMapper, never()).claim(anyLong(), anyString(), any(), any());
        verify(fileMapper, never()).finalizeDeleted(anyLong(), any());
        verify(quotaMapper, never()).release(anyLong(), anyLong(), any());
    }

    @Test
    void diskDeleteFailureLeavesPendingStateAndQuotaUntouchedForRetry() throws Exception {
        UploadFile candidate = oldFile(1L, "11111111-1111-4111-8111-111111111111.png", UploadFile.ACTIVE, 100);
        Path path = writeRecord(candidate);
        // 用非空目录占住同一个受管文件名，让真实 Files.deleteIfExists 抛出 IOException，不改动其他目录。
        Files.delete(path);
        Files.createDirectory(path);
        Path blocker = Files.writeString(path.resolve("retry-later"), "still here");
        when(fileMapper.selectStaleActive(any(), anyInt())).thenReturn(List.of(candidate));
        when(fileMapper.selectStaleReserved(any(), anyInt())).thenReturn(List.of());
        when(fileMapper.selectRetryablePending(any(), anyInt())).thenReturn(List.of());
        when(fileMapper.selectByIdForUpdate(1L)).thenReturn(candidate);
        when(referenceMapper.countByFileId(1L)).thenReturn(0L);
        when(fileMapper.claim(anyLong(), anyString(), any(), any())).thenReturn(1);

        UploadCleanupService.UploadCleanupReport report = service.cleanupOnce();

        assertThat(report.deleted()).isZero();
        assertThat(report.failed()).isEqualTo(1);
        assertThat(blocker).exists();
        verify(fileMapper, never()).finalizeDeleted(anyLong(), any());
        verify(quotaMapper, never()).release(anyLong(), anyLong(), any());
    }

    @Test
    void settlementFailureIsReportedAndNeverCountedAsDeleted() throws Exception {
        UploadFile candidate = oldFile(1L, "11111111-1111-4111-8111-111111111111.png", UploadFile.ACTIVE, 100);
        Path path = writeRecord(candidate);
        when(fileMapper.selectStaleActive(any(), anyInt())).thenReturn(List.of(candidate));
        when(fileMapper.selectStaleReserved(any(), anyInt())).thenReturn(List.of());
        when(fileMapper.selectRetryablePending(any(), anyInt())).thenReturn(List.of());
        when(fileMapper.selectByIdForUpdate(1L)).thenReturn(candidate, asStatus(candidate, UploadFile.DELETE_PENDING));
        when(referenceMapper.countByFileId(1L)).thenReturn(0L);
        when(fileMapper.claim(anyLong(), anyString(), any(), any())).thenReturn(1);
        when(fileMapper.finalizeDeleted(anyLong(), any())).thenReturn(1);
        when(quotaMapper.release(anyLong(), anyLong(), any()))
                .thenThrow(new IllegalStateException("simulated settlement failure"));

        UploadCleanupService.UploadCleanupReport report = service.cleanupOnce();

        assertThat(report.deleted()).isZero();
        assertThat(report.failed()).isEqualTo(1);
        assertThat(path).doesNotExist();
        verify(fileMapper).finalizeDeleted(eq(1L), any());
        verify(quotaMapper).release(eq(7L), eq(100L), any());
    }

    @Test
    void staleTempPartsAreTheOnlyStagingFilesRemoved() throws Exception {
        Path staging = Files.createDirectories(storage.stagingDirectory());
        Path stale = Files.writeString(staging.resolve("upload-stale.part"), "old");
        Path fresh = Files.writeString(staging.resolve("upload-fresh.part"), "new");
        Path unknown = Files.writeString(staging.resolve("manual.part"), "not ours");
        long oldMillis = System.currentTimeMillis() - Duration.ofHours(1).toMillis();
        Files.setLastModifiedTime(stale, FileTime.fromMillis(oldMillis));
        Files.setLastModifiedTime(unknown, FileTime.fromMillis(oldMillis));
        when(fileMapper.selectStaleActive(any(), anyInt())).thenReturn(List.of());
        when(fileMapper.selectStaleReserved(any(), anyInt())).thenReturn(List.of());
        when(fileMapper.selectRetryablePending(any(), anyInt())).thenReturn(List.of());

        UploadCleanupService.UploadCleanupReport report = service.cleanupOnce();

        assertThat(report.deleted()).isEqualTo(1);
        assertThat(stale).doesNotExist();
        assertThat(fresh).exists();
        assertThat(unknown).exists();
        verifyNoInteractions(referenceMapper, quotaMapper);
        verify(fileMapper, never()).claim(anyLong(), anyString(), any(), any());
    }

    @Test
    void disabledCleanupRefusesToRunAndDryRunNeverClaims() throws Exception {
        UploadFile candidate = oldFile(1L, "11111111-1111-4111-8111-111111111111.png", UploadFile.ACTIVE, 100);
        Path path = writeRecord(candidate);
        properties.setCleanupEnabled(false);
        assertThatThrownBy(() -> service.cleanupOnce())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("记录图片清理未启用");
        verifyNoInteractions(fileMapper, referenceMapper, quotaMapper);
        assertThat(path).exists();

        properties.setCleanupEnabled(true);
        properties.setCleanupDryRun(true);
        when(fileMapper.selectStaleActive(any(), anyInt())).thenReturn(List.of(candidate));
        when(fileMapper.selectStaleReserved(any(), anyInt())).thenReturn(List.of());
        when(fileMapper.selectRetryablePending(any(), anyInt())).thenReturn(List.of());
        when(referenceMapper.countByFileId(1L)).thenReturn(0L);

        UploadCleanupService.UploadCleanupReport preview = service.cleanupOnce();

        assertThat(preview.dryRun()).isTrue();
        assertThat(preview.candidates()).singleElement().extracting(UploadCleanupService.UploadCleanupCandidate::action)
                .isEqualTo("DELETE");
        assertThat(path).exists();
        verify(fileMapper, never()).claim(anyLong(), anyString(), any(), any());
        verify(quotaMapper, never()).release(anyLong(), anyLong(), any());
    }

    private UploadFile oldFile(long id, String storageName, String status, long size) {
        UploadFile file = new UploadFile();
        file.setId(id);
        file.setOwnerUserId(7L);
        file.setStorageName(storageName);
        file.setExtension(storageName.substring(storageName.lastIndexOf('.') + 1));
        file.setContentType("image/png");
        file.setSizeBytes(size);
        file.setStatus(status);
        file.setCreatedAt(LocalDateTime.now().minusDays(2));
        file.setUpdatedAt(LocalDateTime.now().minusDays(2));
        return file;
    }

    private Path writeRecord(UploadFile file) throws IOException {
        Path path = storage.recordPath(file.getStorageName());
        Files.createDirectories(path.getParent());
        return Files.write(path, new byte[]{1, 2, 3});
    }

    private static UploadFile asStatus(UploadFile source, String status) {
        UploadFile copy = new UploadFile();
        copy.setId(source.getId());
        copy.setOwnerUserId(source.getOwnerUserId());
        copy.setStorageName(source.getStorageName());
        copy.setExtension(source.getExtension());
        copy.setContentType(source.getContentType());
        copy.setSizeBytes(source.getSizeBytes());
        copy.setStatus(status);
        copy.setCreatedAt(source.getCreatedAt());
        copy.setUpdatedAt(source.getUpdatedAt());
        return copy;
    }

    /** 只提供事务模板需要的生命周期；单据与条件更新由上面的 Mock 模拟。 */
    private static final class TestTransactionManager extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
