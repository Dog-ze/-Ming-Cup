package com.example.backend.ai.settlement;

import com.example.backend.common.BizException;
import com.example.backend.entity.AiChatSettlement;
import com.example.backend.mapper.AiChatSettlementMapper;
import com.example.backend.point.PointService;
import com.example.backend.point.PointProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 结算状态机。所有推进都带状态（以及执行令牌、交付时间）条件，
 * 方法本身不发送内容、不直接修改账户余额。
 */
@Service
@RequiredArgsConstructor
public class AiChatSettlementService {
    public static final String REASON_STALE = "超过120秒仍未完成结算，待人工核对";
    public static final String REASON_REFUND_EXHAUSTED = "退款自动重试已达上限，待人工核对";
    public static final String REASON_LEASE_EXPIRED = "退款处理超时，等待重新核对或补偿";
    private static final int ACK_MAX_ATTEMPTS = 40;
    private static final long ACK_RETRY_DELAY_MILLIS = 25L;

    private final AiChatSettlementMapper settlementMapper;
    private final PointService pointService;
    private final PointProperties pointProperties;
    private final AiChatSettlementProperties properties;

    public record Lease(long settlementId, String token) {
    }

    public record RefundClaim(long settlementId, Long userId, String requestId, int chargedPoints, int retryCount) {
    }

    /**
     * 先插入唯一请求的结算记录，再在同一事务中扣除配置的当前价格。
     * 任一步失败都会一起回滚；重复请求在唯一键或扣分流水处被拒绝。
     */
    @Transactional
    public Lease begin(Long userId, String requestId) {
        if (userId == null || userId <= 0) throw new IllegalArgumentException("用户 ID 不正确");
        if (requestId == null || !requestId.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("请求编号格式不正确");
        }
        int charged = pointProperties.getChatCost();
        if (charged <= 0) throw new IllegalStateException("AI 问茶价格必须大于 0");
        LocalDateTime now = AiChatSettlementPolicy.now();
        AiChatSettlement settlement = new AiChatSettlement();
        settlement.setUserId(userId);
        settlement.setRequestId(requestId);
        settlement.setChargedPoints(charged);
        settlement.setStatus(AiChatSettlementStatus.PROCESSING.name());
        settlement.setRetryCount(0);
        settlement.setAttemptToken(UUID.randomUUID().toString());
        settlement.setCreatedAt(now);
        settlement.setUpdatedAt(now);
        try {
            settlementMapper.insert(settlement);
        } catch (DuplicateKeyException duplicate) {
            throw new BizException(PointService.CHAT_REQUEST_ALREADY_ACCEPTED, "这条问茶请求已受理，请勿重复提交");
        }
        if (settlement.getId() == null) throw new IllegalStateException("结算记录 ID 生成失败");
        try {
            pointService.deductChatForSettlement(userId, requestId, charged, settlement.getId());
        } catch (DuplicateKeyException duplicate) {
            throw new BizException(PointService.CHAT_REQUEST_ALREADY_ACCEPTED, "这条问茶请求已受理，请勿重复提交");
        }
        return new Lease(settlement.getId(), settlement.getAttemptToken());
    }

    public boolean markDeliveryStarted(long id, String token) {
        return settlementMapper.markDeliveryStarted(id, token, AiChatSettlementPolicy.now()) == 1;
    }

    public boolean markSuccess(long id, String token) {
        return settlementMapper.markSuccess(id, token, AiChatSettlementPolicy.now()) == 1;
    }

    public boolean markDeliveryDone(long id, String token) {
        return settlementMapper.markDeliveryDone(id, token, AiChatSettlementPolicy.now()) == 1;
    }

    /**
     * 客户端成功展示 done 事件后回执。由用户和请求编号定位，不要求客户端持有内部执行令牌。
     * 重复回执幂等；已退款或缺少服务端 done 记录的请求绝不能被回执改成成功。
     */
    public boolean acknowledgeDelivery(Long userId, String requestId) {
        if (userId == null || userId <= 0 || requestId == null || !requestId.matches("[A-Za-z0-9_-]{1,64}")) {
            return false;
        }
        for (int attempt = 1; ; attempt++) {
            if (settlementMapper.markSuccessAcknowledged(userId, requestId, AiChatSettlementPolicy.now()) == 1) {
                return true;
            }
            AiChatSettlement current = settlementMapper.findByUserAndRequest(userId, requestId);
            if (current != null && AiChatSettlementStatus.SUCCESS.name().equals(current.getStatus())) {
                return true;
            }
            // done 帧先到客户端、finishDelivery 再落库，两者之间存在极短竞态。
            // 仅在“已开始交付但服务端完成标记尚未写入”时等待重试；其他状态立即失败。
            boolean serverStillCommittingDone = current != null
                    && AiChatSettlementStatus.PROCESSING.name().equals(current.getStatus())
                    && current.getDeliveryStartedAt() != null
                    && current.getDeliveryDoneAt() == null;
            if (!serverStillCommittingDone || attempt >= ACK_MAX_ATTEMPTS) {
                return false;
            }
            try {
                Thread.sleep(ACK_RETRY_DELAY_MILLIS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    public boolean markDeliveryUncertain(long id, String token, String reason) {
        return settlementMapper.markDeliveryUncertain(id, token,
                AiChatSettlementPolicy.safeReason(reason), AiChatSettlementPolicy.now()) == 1;
    }

    /**
     * 只允许“从未开始交付”的本次执行进入待退款。
     * 返回 false 表示记录已被其他流程推进或已有交付痕迹，调用方必须按不确定处理。
     */
    public boolean failBeforeDelivery(long id, String token, String reason) {
        return settlementMapper.failBeforeDelivery(id, token,
                AiChatSettlementPolicy.safeReason(reason), AiChatSettlementPolicy.now()) == 1;
    }

    public int markStaleProcessingForReview(LocalDateTime cutoff, int limit) {
        if (limit <= 0) return 0;
        int processed = 0;
        LocalDateTime now = AiChatSettlementPolicy.now();
        for (Long id : settlementMapper.selectStaleProcessingIds(cutoff, limit)) {
            processed += settlementMapper.markStaleProcessing(id, cutoff, REASON_STALE, now);
        }
        return processed;
    }

    public int markExhaustedRefundsForReview(int limit) {
        if (limit <= 0) return 0;
        int processed = 0;
        LocalDateTime now = AiChatSettlementPolicy.now();
        int maxRetries = properties.getMaxRefundRetries();
        for (Long id : settlementMapper.selectExhaustedRefundIds(maxRetries, limit)) {
            processed += settlementMapper.markRefundExhausted(id, maxRetries, REASON_REFUND_EXHAUSTED, now);
        }
        return processed;
    }

    /** 只接管执行租约已过期的 REFUNDING；退款事务本身仍会加行锁并核对流水。 */
    public int recoverExpiredRefunding(LocalDateTime cutoff, int limit) {
        if (limit <= 0) return 0;
        int processed = 0;
        LocalDateTime now = AiChatSettlementPolicy.now();
        int maxRetries = properties.getMaxRefundRetries();
        for (Long id : settlementMapper.selectExpiredRefundingIds(cutoff, limit)) {
            processed += settlementMapper.recoverExpiredRefunding(id, cutoff, maxRetries,
                    REASON_LEASE_EXPIRED, now);
        }
        return processed;
    }

    public List<Long> findDueRefundIds(LocalDateTime now, int limit) {
        if (limit <= 0) return List.of();
        return settlementMapper.selectDueRefundIds(now, properties.getMaxRefundRetries(), limit);
    }

    @Transactional
    public RefundClaim claimRefund(long settlementId) {
        LocalDateTime now = AiChatSettlementPolicy.now();
        int claimed = settlementMapper.claimRefund(settlementId, now, properties.getMaxRefundRetries());
        if (claimed != 1) return null;
        AiChatSettlement row = settlementMapper.selectById(settlementId);
        if (row == null || !AiChatSettlementStatus.REFUNDING.name().equals(row.getStatus())) {
            throw new IllegalStateException("退款领取后的结算记录状态异常");
        }
        return new RefundClaim(row.getId(), row.getUserId(), row.getRequestId(),
                row.getChargedPoints(), row.getRetryCount());
    }
}
