package com.example.backend.admin.ai.vo;

import java.time.LocalDateTime;

public record AdminAiErrorVO(
        Long id, Long userId, String requestId, String scope, String intent, String teaName,
        String status, Integer retryCount, Long durationMs, String errorStage, String errorCode,
        LocalDateTime createdAt, LocalDateTime updatedAt, String errorType
) {
}
