package com.example.backend.admin.ai.settlement.vo;

import java.time.LocalDateTime;
import java.util.List;

/** 管理端只读结算视图；列表的 transactions 为空，详情才带关联积分流水。 */
public record AdminAiSettlementVO(
        Long id, Long userId, String requestId, Integer chargedPoints, String status, Integer retryCount,
        String errorReason, String refundErrorReason, LocalDateTime deliveryStartedAt,
        LocalDateTime refundNextRetryAt, LocalDateTime finishedAt, LocalDateTime createdAt,
        LocalDateTime updatedAt, List<AdminAiSettlementPointVO> transactions
) {
}
