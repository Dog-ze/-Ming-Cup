package com.example.backend.admin.ai.settlement;

/** 异常积分核对列表条件。onlyAbnormal 只筛待处理/异常状态，不改变任何结算数据。 */
public record AdminAiSettlementQuery(
        Long page, Long pageSize, Long userId, String requestId, String status, Boolean onlyAbnormal
) {
}
