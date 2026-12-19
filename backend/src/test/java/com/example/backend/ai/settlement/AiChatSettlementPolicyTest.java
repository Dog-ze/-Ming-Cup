package com.example.backend.ai.settlement;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiChatSettlementPolicyTest {
    private final LocalDateTime now = LocalDateTime.of(2026, 12, 19, 15, 0, 0);

    @Test
    void retryBackoffDoublesAndStopsAtTheFifthAttempt() {
        AiChatSettlementProperties properties = new AiChatSettlementProperties();
        assertEquals(now.plusSeconds(30), AiChatSettlementPolicy.nextRetryAt(now, 1, properties));
        assertEquals(now.plusSeconds(60), AiChatSettlementPolicy.nextRetryAt(now, 2, properties));
        assertEquals(now.plusSeconds(120), AiChatSettlementPolicy.nextRetryAt(now, 3, properties));
        assertEquals(now.plusSeconds(240), AiChatSettlementPolicy.nextRetryAt(now, 4, properties));
        assertNull(AiChatSettlementPolicy.nextRetryAt(now, 5, properties));
        assertNull(AiChatSettlementPolicy.nextRetryAt(now, 6, properties));
    }

    @Test
    void retryBackoffIsBoundedAndToleratesInvalidConfiguration() {
        AiChatSettlementProperties properties = new AiChatSettlementProperties();
        properties.setMaxRefundRetries(100);
        properties.setRefundRetryBaseSeconds(30);
        properties.setRefundRetryMaxSeconds(300);
        assertEquals(now.plusSeconds(240), AiChatSettlementPolicy.nextRetryAt(now, 4, properties));
        assertEquals(now.plusSeconds(300), AiChatSettlementPolicy.nextRetryAt(now, 5, properties));
        assertEquals(now.plusSeconds(300), AiChatSettlementPolicy.nextRetryAt(now, 80, properties));

        properties.setRefundRetryBaseSeconds(0);
        properties.setRefundRetryMaxSeconds(-1);
        assertEquals(now.plusSeconds(1), AiChatSettlementPolicy.nextRetryAt(now, 1, properties));
    }

    @Test
    void reasonIsNeverNullOrLongerThanTheColumnLimit() {
        assertEquals("未提供异常原因", AiChatSettlementPolicy.safeReason(null));
        assertEquals("未提供异常原因", AiChatSettlementPolicy.safeReason("  \n "));
        assertEquals("退款失败", AiChatSettlementPolicy.safeReason("  退款失败 \n"));

        String emojiReason = "茶".repeat(499) + "🍵🍵";
        String truncated = AiChatSettlementPolicy.safeReason(emojiReason);
        assertEquals(500, truncated.codePointCount(0, truncated.length()));
        assertTrue(truncated.endsWith("🍵"));
    }

    @Test
    void exposesExactlyTheSixSettlementStates() {
        assertEquals(
                Arrays.asList("PROCESSING", "SUCCESS", "REFUND_PENDING", "REFUNDING", "REFUNDED", "REVIEW_REQUIRED"),
                Arrays.stream(AiChatSettlementStatus.values()).map(Enum::name).toList());
    }
}
