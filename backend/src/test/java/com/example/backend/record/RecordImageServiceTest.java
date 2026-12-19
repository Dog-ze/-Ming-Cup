package com.example.backend.record;

import com.example.backend.common.BizException;
import com.example.backend.entity.UploadFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RecordImageServiceTest {
    private static final byte[] PNG = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private RecordImageProperties properties;
    private RecordImageStorage storage;
    private UploadFileTxService transactions;
    private RecordImageService service;

    @BeforeEach
    void setUp() throws Exception {
        Path root = testDirectory();
        properties = new RecordImageProperties();
        properties.setRecordDirectory(root.resolve("records").toString());
        properties.setStagingDirectory(root.resolve("staging").toString());
        storage = spy(new RecordImageStorage(properties));
        transactions = mock(UploadFileTxService.class);
        service = new RecordImageService(properties, storage, transactions);
    }

    @Test
    void storesValidatedPngAsReservedThenActivatesAndReturnsOnlyManagedUrl() throws Exception {
        stubReservation(new AtomicReference<>());

        var uploaded = service.store(image(PNG), 7L);

        assertThat(uploaded.url()).matches("/uploads/records/[0-9a-f-]+\\.png");
        String storageName = uploaded.url().substring("/uploads/records/".length());
        assertThat(Files.readAllBytes(storage.recordPath(storageName))).isEqualTo(PNG);
        assertDirectoryEmpty(storage.stagingDirectory());
        verify(transactions).reserve(eq(7L), eq((long) PNG.length), eq(storageName),
                eq("png"), eq("image/png"));
        verify(transactions).activate(11L, 7L);
        verify(transactions, never()).markFailedAndRelease(anyLong(), anyLong());
    }

    @Test
    void rejectsNonImageWithoutWritingDiskOrTouchingQuota() {
        MockMultipartFile file = new MockMultipartFile("file", "notes.txt", "text/plain", "not an image".getBytes());

        assertThatThrownBy(() -> service.store(file, 7L))
                .isInstanceOf(BizException.class)
                .hasMessage("只能上传 JPG、PNG 或 WebP 图片");

        verifyNoInteractions(transactions);
        assertThat(storage.stagingDirectory()).doesNotExist();
        assertThat(storage.recordsDirectory()).doesNotExist();
    }

    @Test
    void rejectsFakePngAndRemovesTemporaryBytesWithoutReservation() throws Exception {
        MockMultipartFile fake = new MockMultipartFile(
                "file", "fake.png", "image/png", "<script>alert(1)</script>".getBytes());

        assertThatThrownBy(() -> service.store(fake, 7L))
                .isInstanceOf(BizException.class)
                .hasMessage("图片内容与文件类型不匹配");

        verifyNoInteractions(transactions);
        assertDirectoryEmpty(storage.stagingDirectory());
        assertThat(Files.exists(storage.recordsDirectory())).isFalse();
    }

    @Test
    void rejectedQuotaReservationRemovesStagingAndNeverPublishes() throws Exception {
        when(transactions.reserve(eq(7L), anyLong(), anyString(), eq("png"), eq("image/png")))
                .thenThrow(new BizException(400, "图片存储空间不足"));

        assertThatThrownBy(() -> service.store(image(PNG), 7L))
                .isInstanceOf(BizException.class)
                .hasMessage("图片存储空间不足");

        assertDirectoryEmpty(storage.stagingDirectory());
        assertThat(storage.recordsDirectory()).doesNotExist();
        verify(transactions, never()).activate(anyLong(), anyLong());
    }

    @Test
    void publishFailureRemovesStagingAndSettlesReservedQuotaAtMostOnce() throws Exception {
        AtomicReference<UploadFile> reserved = new AtomicReference<>();
        stubReservation(reserved);
        doThrow(new IOException("simulated publish failure")).when(storage).publish(any(Path.class), anyString());
        when(transactions.markFailedAndRelease(11L, 7L)).thenReturn(true);

        assertThatThrownBy(() -> service.store(image(PNG), 7L))
                .isInstanceOf(BizException.class)
                .hasMessage("图片保存失败，请稍后重试");

        assertThat(Files.exists(storage.recordPath(reserved.get().getStorageName()))).isFalse();
        assertDirectoryEmpty(storage.stagingDirectory());
        verify(transactions).markFailedAndRelease(11L, 7L);
        verify(transactions, never()).activate(anyLong(), anyLong());
    }

    @Test
    void activationFailureDeletesPublishedFileThenSettlesQuota() throws Exception {
        AtomicReference<UploadFile> reserved = new AtomicReference<>();
        stubReservation(reserved);
        doThrow(new RuntimeException("simulated activation failure")).when(transactions).activate(11L, 7L);
        when(transactions.markFailedAndRelease(11L, 7L)).thenReturn(true);

        assertThatThrownBy(() -> service.store(image(PNG), 7L))
                .isInstanceOf(BizException.class)
                .hasMessage("图片上传未完成，请重新上传");

        assertThat(Files.exists(storage.recordPath(reserved.get().getStorageName()))).isFalse();
        verify(storage).deletePublished(reserved.get().getStorageName());
        verify(transactions).markFailedAndRelease(11L, 7L);
    }

    @Test
    void activationFailureKeepsReservationForCleanupWhenPublishedFileCannotBeDeleted() throws Exception {
        stubReservation(new AtomicReference<>());
        doThrow(new IOException("simulated delete failure"))
                .when(storage).deletePublished(anyString());
        doThrow(new RuntimeException("simulated activation failure")).when(transactions).activate(11L, 7L);

        assertThatThrownBy(() -> service.store(image(PNG), 7L))
                .isInstanceOf(BizException.class)
                .hasMessage("图片上传未完成，请重新上传");

        ArgumentCaptor<String> storageName = ArgumentCaptor.forClass(String.class);
        verify(storage).deletePublished(storageName.capture());
        assertThat(Files.exists(storage.recordPath(storageName.getValue()))).isTrue();
        verify(transactions, never()).markFailedAndRelease(anyLong(), anyLong());
    }

    private void stubReservation(AtomicReference<UploadFile> reserved) {
        when(transactions.reserve(eq(7L), anyLong(), anyString(), eq("png"), eq("image/png")))
                .thenAnswer(invocation -> {
                    UploadFile file = new UploadFile();
                    file.setId(11L);
                    file.setOwnerUserId(7L);
                    file.setStorageName(invocation.getArgument(2));
                    file.setSizeBytes(invocation.getArgument(1));
                    file.setStatus(UploadFile.RESERVED);
                    reserved.set(file);
                    return file;
                });
    }

    private static MockMultipartFile image(byte[] bytes) {
        return new MockMultipartFile("file", "my tea photo.png", "image/png", bytes);
    }

    private static void assertDirectoryEmpty(Path directory) throws IOException {
        try (var entries = Files.list(directory)) {
            assertThat(entries).isEmpty();
        }
    }

    /**
     * Windows 下 JUnit 的系统临时目录偶尔无法自动删除，
     * 因此测试文件统一放在 Maven 的 target 目录中。
     */
    private Path testDirectory() throws Exception {
        return Files.createDirectories(
                Path.of("target", "record-image-test-" + UUID.randomUUID())
        );
    }
}
