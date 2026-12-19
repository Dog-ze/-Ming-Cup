package com.example.backend.entity;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class UploadFile {
    public static final String RESERVED = "RESERVED";
    public static final String ACTIVE = "ACTIVE";
    public static final String DELETE_PENDING = "DELETE_PENDING";
    public static final String DELETED = "DELETED";
    public static final String FAILED = "FAILED";

    private Long id;
    private Long ownerUserId;
    private String storageName;
    private String extension;
    private String contentType;
    private Long sizeBytes;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime deletedAt;
    private LocalDateTime lastCleanupAttemptAt;
    private Integer cleanupAttempts;
}
