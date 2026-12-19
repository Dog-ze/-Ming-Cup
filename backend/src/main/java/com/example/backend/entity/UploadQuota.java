package com.example.backend.entity;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class UploadQuota {
    private Long userId;
    private Long usedBytes;
    private LocalDateTime updatedAt;
}
