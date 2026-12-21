package com.example.backend.admin.ai.vo;

import java.time.LocalDateTime;

/** 列表和详情只展示问答的分类及处理指标。 */
public record AdminAiLogVO(
        Long id, Long userId, String requestId, String scope, String intent, String teaName,
        String status, Integer retryCount, Long durationMs, String errorStage, String errorCode,
        LocalDateTime createdAt, LocalDateTime updatedAt,
        String retryStage, String retryReason, Long retryElapsedMs, Integer retryDelayMs
) {
}
