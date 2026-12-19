package com.example.backend.admin.ai.settlement.vo;

import java.time.LocalDateTime;

/** 结算表查询行，不包含内部执行令牌 attemptToken。 */
public record AdminAiSettlementRow(
        Long id, Long userId, String requestId, Integer chargedPoints, String status, Integer retryCount,
        String errorReason, String refundErrorReason, LocalDateTime deliveryStartedAt,
        LocalDateTime refundNextRetryAt, LocalDateTime finishedAt, LocalDateTime createdAt, LocalDateTime updatedAt
) {
}
