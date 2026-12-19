package com.example.backend.ai.settlement;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/** 纯函数策略，便于不用数据库验证退避与状态边界。 */
public final class AiChatSettlementPolicy {
    public static final int MAX_REASON_LENGTH = 500;

    private AiChatSettlementPolicy() {
    }

    /**
     * retryCount 是已经领取并尝试过的次数。失败后按 30、60、120、240 秒退避；
     * 第五次失败已无剩余次数，因此不再安排下次重试时间。
     */
    public static LocalDateTime nextRetryAt(LocalDateTime now, int retryCount, AiChatSettlementProperties properties) {
        if (retryCount >= properties.getMaxRefundRetries()) return null;
        int base = Math.max(1, properties.getRefundRetryBaseSeconds());
        int max = Math.max(base, properties.getRefundRetryMaxSeconds());
        int shift = Math.max(0, Math.min(retryCount - 1, 20));
        long seconds;
        try {
            seconds = Math.min((long) max, Math.multiplyExact((long) base, 1L << shift));
        } catch (ArithmeticException overflow) {
            seconds = max;
        }
        return now.plusSeconds(seconds);
    }

    public static String safeReason(String reason) {
        if (reason == null || reason.isBlank()) return "未提供异常原因";
        String text = reason.strip();
        if (text.codePointCount(0, text.length()) <= MAX_REASON_LENGTH) return text;
        return text.substring(0, text.offsetByCodePoints(0, MAX_REASON_LENGTH));
    }

    public static LocalDateTime now() {
        return LocalDateTime.now().truncatedTo(ChronoUnit.MILLIS);
    }
}
