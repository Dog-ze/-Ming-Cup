package com.example.backend.record;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * 只操作受控 records / staging 目录。文件发布使用同文件系统原子重命名，
 * 不覆盖已有文件，也不把请求 URL 当路径。
 */
@Component
public class RecordImageStorage {
    private final RecordImageProperties properties;

    public RecordImageStorage(RecordImageProperties properties) {
        this.properties = properties;
    }

    public Path recordsDirectory() {
        return Path.of(properties.getRecordDirectory()).toAbsolutePath().normalize();
    }

    public Path stagingDirectory() {
        return Path.of(properties.getStagingDirectory()).toAbsolutePath().normalize();
    }

    public StagedImage writeStaging(InputStream input) throws IOException {
        Path directory = stagingDirectory();
        Files.createDirectories(directory);
        Path staged = Files.createTempFile(directory, "upload-", ".part");
        try {
            long sizeBytes;
            try (OutputStream output = Files.newOutputStream(staged)) {
                sizeBytes = input.transferTo(output);
            }
            return new StagedImage(staged, sizeBytes);
        } catch (IOException | RuntimeException exception) {
            deleteQuietly(staged);
            throw exception;
        }
    }

    /**
     * 同一个存储目录内的 staging 与 records 应位于同一文件系统；不支持原子移动时
     * 不退回非原子复制，而是报错交给预占回收逻辑处理。
     */
    public void publish(Path staged, String storageName) throws IOException {
        Path target = recordPath(storageName);
        Files.createDirectories(target.getParent());
        try {
            Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException exception) {
            throw new IOException("staging 与 records 不在同一支持原子重命名的文件系统", exception);
        }
    }

    public boolean deletePublished(String storageName) throws IOException {
        return Files.deleteIfExists(recordPath(storageName));
    }

    public boolean existsPublished(String storageName) {
        try {
            return Files.exists(recordPath(storageName));
        } catch (IllegalArgumentException exception) {
            return true;
        }
    }

    public Path recordPath(String storageName) {
        String validName = RecordImageUrls.validStorageName(storageName);
        Path directory = recordsDirectory();
        Path target = directory.resolve(validName).normalize();
        if (!target.getParent().equals(directory)) {
            throw new IllegalArgumentException("文件目标不在受控目录内");
        }
        return target;
    }

    public void deleteQuietly(Path path) {
        if (path == null) return;
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 暂存垃圾只会占用 staging 目录；业务失败路径仍以原始异常为准并已写日志。
        }
    }

    public record StagedImage(Path path, long sizeBytes) {
    }
}
