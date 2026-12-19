package com.example.backend.ai.settlement;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.backend.entity.AiChatSettlement;
import com.example.backend.entity.UserPointAccount;
import com.example.backend.entity.UserPointTransaction;
import com.example.backend.mapper.AiChatSettlementMapper;
import com.example.backend.mapper.UserPointAccountMapper;
import com.example.backend.mapper.UserPointTransactionMapper;
import com.example.backend.point.PointType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;

/**
 * 退款执行器。领取动作已经独立提交；真正的余额增加、退款流水和 REFUNDED 状态
 * 在一个数据库事务中完成。锁顺序为结算记录 → 积分账户，和正常提交流程隔离。
 */
@Slf4j
@Service
public class AiChatRefundService {
    /** 一次退款调用的可判定结果，调用方不能用“是否立即到账”代替全部状态。 */
    public enum RefundOutcome {
        REFUNDED,
        PENDING,
        REVIEW_REQUIRED,
        UNKNOWN
    }

    private final AiChatSettlementMapper settlementMapper;
    private final AiChatSettlementService settlementService;
    private final UserPointAccountMapper accountMapper;
    private final UserPointTransactionMapper transactionMapper;
    private final AiChatSettlementProperties properties;
    private final TransactionTemplate transactionTemplate;

    public AiChatRefundService(AiChatSettlementMapper settlementMapper,
                               AiChatSettlementService settlementService,
                               UserPointAccountMapper accountMapper,
                               UserPointTransactionMapper transactionMapper,
                               AiChatSettlementProperties properties,
                               PlatformTransactionManager transactionManager) {
        this.settlementMapper = settlementMapper;
        this.settlementService = settlementService;
        this.accountMapper = accountMapper;
        this.transactionMapper = transactionMapper;
        this.properties = properties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 为一条待退款记录领取一次尝试并立即执行。返回前重新读取结算状态，
     * 避免把并发执行者已经领取、已退款成功或提交结果不明误报为退款失败。
     */
    public RefundOutcome refundNow(long settlementId) {
        AiChatSettlementService.RefundClaim claim = settlementService.claimRefund(settlementId);
        if (claim == null) return currentOutcome(settlementId);
        return executeClaim(claim) ? RefundOutcome.REFUNDED : currentOutcome(settlementId);
    }

    private boolean executeClaim(AiChatSettlementService.RefundClaim claim) {
        try {
            Boolean completed = transactionTemplate.execute(status -> refundInTransaction(claim));
            return Boolean.TRUE.equals(completed);
        } catch (RuntimeException failure) {
            log.warn("AI_CHAT_REFUND_ATTEMPT_FAILED settlementId={} type={}",
                    claim.settlementId(), failure.getClass().getSimpleName());
            recordFailure(claim, failure);
            return false;
        }
    }

    /**
     * 实际入账事务。对结算行加锁后再重新读取状态和金额，任何并发执行者都只能
     * 成功入账一次；发现流水不一致时只把记录转为人工核对，不改变余额。
     */
    private boolean refundInTransaction(AiChatSettlementService.RefundClaim claim) {
        long settlementId = claim.settlementId();
        AiChatSettlement settlement = settlementMapper.selectByIdForUpdate(settlementId);
        if (settlement == null) throw new IllegalStateException("结算记录不存在");
        if (AiChatSettlementStatus.REFUNDED.name().equals(settlement.getStatus())) return true;
        if (!AiChatSettlementStatus.REFUNDING.name().equals(settlement.getStatus())) {
            log.warn("AI_CHAT_REFUND_CLAIM_LOST settlementId={} status={}", settlementId, settlement.getStatus());
            return false;
        }
        if (!Integer.valueOf(claim.retryCount()).equals(settlement.getRetryCount())) {
            // 租约恢复后记录可能已被另一个执行者以更大的 retry_count 重新领取。
            log.warn("AI_CHAT_REFUND_CLAIM_FENCED settlementId={} claimedRetry={} actualRetry={}",
                    settlementId, claim.retryCount(), settlement.getRetryCount());
            return false;
        }

        Long userId = settlement.getUserId();
        String requestId = settlement.getRequestId();
        Integer chargedValue = settlement.getChargedPoints();
        if (userId == null || userId <= 0 || requestId == null || chargedValue == null || chargedValue <= 0) {
            markAnomaly(claim, "结算记录缺少有效的用户、请求或扣分金额");
            return false;
        }
        int charged = chargedValue;
        String debitKey = "ai-chat:" + userId + ":" + requestId;
        String refundKey = "ai-chat-refund:" + userId + ":" + requestId;
        UserPointTransaction debit = transactionByKey(debitKey);
        if (!validDebit(debit, userId, charged, settlementId)) {
            markAnomaly(claim, "原始扣分流水缺失、金额不一致或关联结算记录不正确");
            return false;
        }

        UserPointTransaction existingRefund = transactionByKey(refundKey);
        if (existingRefund != null) {
            if (!validRefund(existingRefund, userId, charged, settlementId)) {
                markAnomaly(claim, "已存在退款流水，但其金额、状态或关联结算记录异常");
                return false;
            }
            if (settlementMapper.completeRefund(settlementId, claim.retryCount(), AiChatSettlementPolicy.now()) != 1) {
                throw new IllegalStateException("退款流水已存在，但结算状态更新失败");
            }
            return true;
        }

        // 必须已有账户；缺失账户却存在成功扣分流水本身也是异常，不能凭空补一个账户。
        UserPointAccount accountBeforeLock = accountMapper.selectById(userId);
        if (accountBeforeLock == null) {
            markAnomaly(claim, "原始扣分用户积分账户不存在");
            return false;
        }
        accountMapper.createOrLock(userId);
        if (accountMapper.increase(userId, charged) != 1) {
            markAnomaly(claim, "退款入账时未找到可增加的积分账户");
            return false;
        }
        UserPointAccount accountAfter = accountMapper.selectById(userId);
        if (accountAfter == null || accountAfter.getBalance() == null) {
            throw new IllegalStateException("退款后无法读取积分余额");
        }

        UserPointTransaction refund = new UserPointTransaction();
        refund.setUserId(userId);
        refund.setType(PointType.AI_CHAT_REFUND.name());
        refund.setChangeAmount(charged);
        refund.setBalanceAfter(accountAfter.getBalance());
        refund.setBusinessKey(refundKey);
        refund.setRelatedRecordId(settlementId);
        refund.setStatus("SUCCESS");
        refund.setDescription("AI 问茶异常，积分已退回");
        transactionMapper.insert(refund);
        if (settlementMapper.completeRefund(settlementId, claim.retryCount(), AiChatSettlementPolicy.now()) != 1) {
            throw new IllegalStateException("退款入账后更新结算状态失败");
        }
        return true;
    }

    private UserPointTransaction transactionByKey(String businessKey) {
        return transactionMapper.selectOne(new LambdaQueryWrapper<UserPointTransaction>()
                .eq(UserPointTransaction::getBusinessKey, businessKey));
    }

    private static boolean validDebit(UserPointTransaction debit, Long userId, int charged, long settlementId) {
        return debit != null
                && userId.equals(debit.getUserId())
                && PointType.AI_CHAT_DEBIT.name().equals(debit.getType())
                && Integer.valueOf(-charged).equals(debit.getChangeAmount())
                && "SUCCESS".equals(debit.getStatus())
                && Long.valueOf(settlementId).equals(debit.getRelatedRecordId());
    }

    private static boolean validRefund(UserPointTransaction refund, Long userId, int charged, long settlementId) {
        return refund != null
                && userId.equals(refund.getUserId())
                && PointType.AI_CHAT_REFUND.name().equals(refund.getType())
                && Integer.valueOf(charged).equals(refund.getChangeAmount())
                && "SUCCESS".equals(refund.getStatus())
                && Long.valueOf(settlementId).equals(refund.getRelatedRecordId());
    }

    private void markAnomaly(AiChatSettlementService.RefundClaim claim, String reason) {
        if (settlementMapper.markRefundAnomaly(claim.settlementId(), claim.retryCount(),
                AiChatSettlementPolicy.safeReason(reason),
                AiChatSettlementPolicy.now()) != 1) {
            throw new IllegalStateException("退款流水异常，但结算记录转人工核对失败");
        }
    }

    private void recordFailure(AiChatSettlementService.RefundClaim claim, RuntimeException failure) {
        String reason = describeFailure(failure);
        int maxRetries = properties.getMaxRefundRetries();
        try {
            LocalDateTime now = AiChatSettlementPolicy.now();
            LocalDateTime nextRetryAt = AiChatSettlementPolicy.nextRetryAt(now, claim.retryCount(), properties);
            int updated = settlementMapper.recordRefundFailure(claim.settlementId(), claim.retryCount(), maxRetries,
                    nextRetryAt, reason, now);
            if (updated != 1) {
                log.info("AI_CHAT_REFUND_FAILURE_IGNORED_STALE_CLAIM settlementId={} retry={}",
                        claim.settlementId(), claim.retryCount());
            }
        } catch (RuntimeException databaseFailure) {
            // 保留 REFUNDING，由租约过期后的补偿任务再次处理。
            log.warn("AI_CHAT_REFUND_FAILURE_RECORD_FAILED settlementId={} type={}",
                    claim.settlementId(), databaseFailure.getClass().getSimpleName());
        }
    }

    /** 从已提交的事实判断结果；读取失败时不能宣称已退款，也不能断言一定需要人工。 */
    private RefundOutcome currentOutcome(long settlementId) {
        try {
            AiChatSettlement current = settlementMapper.selectById(settlementId);
            if (current == null) return RefundOutcome.UNKNOWN;
            String status = current.getStatus();
            if (AiChatSettlementStatus.REFUNDED.name().equals(status)) return RefundOutcome.REFUNDED;
            if (AiChatSettlementStatus.REFUND_PENDING.name().equals(status)
                    || AiChatSettlementStatus.REFUNDING.name().equals(status)) return RefundOutcome.PENDING;
            if (AiChatSettlementStatus.REVIEW_REQUIRED.name().equals(status)) return RefundOutcome.REVIEW_REQUIRED;
            return RefundOutcome.UNKNOWN;
        } catch (RuntimeException databaseFailure) {
            log.warn("AI_CHAT_REFUND_OUTCOME_READ_FAILED settlementId={} type={}",
                    settlementId, databaseFailure.getClass().getSimpleName());
            return RefundOutcome.UNKNOWN;
        }
    }

    private static String describeFailure(RuntimeException failure) {
        String message = failure.getMessage();
        String detail = message == null || message.isBlank()
                ? failure.getClass().getSimpleName()
                : failure.getClass().getSimpleName() + ": " + message;
        return AiChatSettlementPolicy.safeReason("退款入账失败：" + detail);
    }
}
