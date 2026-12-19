package com.example.backend.ai.settlement;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 异常问茶清理工。超时只进入人工核对；自动退款只来自“明确失败且零输出”的
 * REFUND_PENDING，或已花费一次尝试但租约过期的 REFUNDING。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AiChatCompensationJob {
    private final AiChatSettlementService settlementService;
    private final AiChatRefundService refundService;
    private final AiChatSettlementProperties properties;

    @Scheduled(fixedDelayString = "${app.ai-settlement.job-interval-ms:30000}",
            initialDelayString = "${app.ai-settlement.job-initial-delay-ms:30000}")
    public void compensate() {
        // 无论配置多大，一轮最多处理 50 条，避免积压时一次占用过多数据库连接或锁。
        int batchSize = properties.getBatchSize();
        if (batchSize <= 0) {
            log.warn("AI_CHAT_COMPENSATION_DISABLED reason=non-positive-batch-size");
            return;
        }
        int batch = Math.min(50, batchSize);
        // 为真正已扣款、等待退款的记录预留至少四分之一预算，维护阶段即使积压再多也不能吃光。
        int refundReserve = Math.max(1, batch / 4);
        int maintenanceLimit = batch - refundReserve;
        int maintenanceRemaining = maintenanceLimit;
        LocalDateTime now = AiChatSettlementPolicy.now();
        if (maintenanceRemaining > 0) {
            try {
                maintenanceRemaining -= settlementService.markStaleProcessingForReview(
                        now.minusSeconds(Math.max(1, properties.getStaleProcessingSeconds())), maintenanceRemaining);
            } catch (RuntimeException failure) {
                log.warn("AI_CHAT_COMPENSATION_STALE_FAILED type={}", failure.getClass().getSimpleName());
            }
        }
        if (maintenanceRemaining > 0) {
            try {
                maintenanceRemaining -= settlementService.markExhaustedRefundsForReview(maintenanceRemaining);
            } catch (RuntimeException failure) {
                log.warn("AI_CHAT_COMPENSATION_EXHAUSTED_FAILED type={}", failure.getClass().getSimpleName());
            }
        }
        if (maintenanceRemaining > 0) {
            try {
                maintenanceRemaining -= settlementService.recoverExpiredRefunding(
                        now.minusSeconds(Math.max(1, properties.getRefundLeaseSeconds())), maintenanceRemaining);
            } catch (RuntimeException failure) {
                log.warn("AI_CHAT_COMPENSATION_LEASE_FAILED type={}", failure.getClass().getSimpleName());
            }
        }
        // 维护阶段没有用完的额度也留给退款；两者合计仍不超过原始批次上限。
        int remaining = refundReserve + Math.max(0, maintenanceRemaining);
        List<Long> due;
        try {
            due = settlementService.findDueRefundIds(now, remaining);
        } catch (RuntimeException failure) {
            log.warn("AI_CHAT_COMPENSATION_QUERY_FAILED type={}", failure.getClass().getSimpleName());
            return;
        }
        for (Long id : due) {
            if (remaining-- <= 0) break;
            try {
                refundService.refundNow(id);
            } catch (RuntimeException failure) {
                log.warn("AI_CHAT_COMPENSATION_REFUND_FAILED settlementId={} type={}",
                        id, failure.getClass().getSimpleName());
            }
        }
    }
}
