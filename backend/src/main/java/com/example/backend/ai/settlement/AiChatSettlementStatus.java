package com.example.backend.ai.settlement;

/** 结算记录的六种状态，状态迁移只能通过带旧状态条件的 SQL 完成。 */
public enum AiChatSettlementStatus {
    PROCESSING,
    SUCCESS,
    REFUND_PENDING,
    REFUNDING,
    REFUNDED,
    REVIEW_REQUIRED
}
