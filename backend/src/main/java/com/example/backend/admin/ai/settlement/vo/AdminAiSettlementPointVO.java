package com.example.backend.admin.ai.settlement.vo;

import java.time.LocalDateTime;

/** 与一条 AI 问茶结算关联的积分流水，只读展示。 */
public record AdminAiSettlementPointVO(
        Long id, String type, Integer changeAmount, Integer balanceAfter, String businessKey,
        String status, String description, LocalDateTime createdAt
) {
}
