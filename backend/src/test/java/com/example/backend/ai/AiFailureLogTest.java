package com.example.backend.ai;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.backend.ai.dto.AiChatRequest;
import com.example.backend.ai.settlement.AiChatRefundService;
import com.example.backend.ai.settlement.AiChatSettlementService;
import com.example.backend.common.BizException;
import com.example.backend.mapper.TeaMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.ExpectedCount.twice;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class AiFailureLogTest {
    private static final String URL = "http://tea.test/chat/completions";
    private final Logger logger = (Logger) LoggerFactory.getLogger(AiFailureLog.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private static final long SETTLEMENT_ID = 101L;
    private final AiChatSettlementService settlements = mock(AiChatSettlementService.class);
    private final AiChatRefundService refunds = mock(AiChatRefundService.class);
    private final TeaMapper teas = mock(TeaMapper.class);
    private final AiBrewGuideRateLimiter limiter = mock(AiBrewGuideRateLimiter.class);
    private final JsonMapper mapper = new JsonMapper();
    private final AiChatRequest request = new AiChatRequest("private-question", "泉州市", null, null, "chat-123",
            List.of(new TeaQuestionClassifier.Turn(TeaQuestionClassifier.Role.user, "private-history")));
    private MockRestServiceServer server;
    private AiChatService chat;
    private AiChatRetry retry;

    @BeforeEach
    void setUp() {
        logs.start();
        logger.addAppender(logs);
        var builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        var config = new AiProperties();
        config.setBaseUrl("http://tea.test");
        config.setApiKey("private-key");
        config.setModel("test");
        config.setChatRetryDelayMillis(0);
        retry = new AiChatRetry(config);
        when(settlements.begin(any(), any())).thenReturn(new AiChatSettlementService.Lease(SETTLEMENT_ID, "attempt-token"));
        when(settlements.markDeliveryStarted(anyLong(), any())).thenReturn(true);
        when(settlements.markSuccess(anyLong(), any())).thenReturn(true);
        when(settlements.failBeforeDelivery(anyLong(), any(), any())).thenReturn(true);
        when(settlements.markDeliveryUncertain(anyLong(), any(), any())).thenReturn(true);
        when(refunds.refundNow(anyLong())).thenReturn(AiChatRefundService.RefundOutcome.REFUNDED);
        var client = new DeepSeekClient(builder.build(), config, mapper);
        chat = new AiChatService(teas, null, null, null, client, limiter, settlements, refunds, config,
                new TeaQuestionClassifier(client, mapper), mapper, retry, mock(AiQuestionLogService.class),
                mock(com.example.backend.mapper.TeaRecordMapper.class),
                mock(com.example.backend.mapper.TeaRecommendFeedbackMapper.class));
    }

    @AfterEach
    void checkLogs() {
        retry.shutdown();
        logger.detachAppender(logs);
        logs.stop();
        server.verify();
        for (var entry : logs.list) {
            assertThat(entry.getThrowableProxy()).isNull();
            assertThat(entry.getFormattedMessage()).startsWith("AI_FAILURE requestId=chat-123 ")
                    .containsPattern("stageMs=\\d+ totalMs=\\d+")
                    .doesNotContain("private-", "一盏茗", "泉州市", "Bearer");
        }
    }

    @Test
    void connectTimeoutLogsFinalClassificationFailureOnceAndRefundsOnce() {
        server.expect(twice(), requestTo(URL)).andRespond(req -> {
            throw new HttpConnectTimeoutException("private-key private-question");
        });
        assertThatThrownBy(this::ask).isInstanceOf(BizException.class).hasMessage("AI 服务暂时不可用，请稍后重试");
        assertThat(onlyLog()).contains("stage=CLASSIFY reason=CONNECT_TIMEOUT", "type=HttpConnectTimeoutException");
        verify(refunds).refundNow(SETTLEMENT_ID);
    }

    @Test
    void invalidClassificationDoesNotExposeRawModelOutput() {
        server.expect(twice(), requestTo(URL)).andRespond(withSuccess(completion("private-invalid"), MediaType.APPLICATION_JSON));
        assertThatThrownBy(this::ask).isInstanceOf(BizException.class);
        assertThat(onlyLog()).contains("stage=CLASSIFY reason=INVALID_CLASSIFICATION");
    }

    @Test
    void nonStreamingAuthFailureIncludesOnlyStatus() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("private-key"));
        assertThatThrownBy(this::ask).isInstanceOf(BizException.class);
        assertThat(onlyLog()).contains("stage=CLASSIFY reason=UPSTREAM_HTTP", "httpStatus=401");
    }

    @Test
    void rateLimitFromProviderIsDifferentFromLocalRateLimit() {
        classify();
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).body("private-upstream"));
        assertThatThrownBy(this::ask).isInstanceOf(BizException.class);
        assertThat(onlyLog()).contains("stage=ANSWER reason=UPSTREAM_HTTP", "httpStatus=429");
        verify(refunds).refundNow(SETTLEMENT_ID);
    }

    @Test
    void localRateLimitDoesNotChargeOrContactProvider() {
        doThrow(new BizException(42901, "private-limit")).when(limiter).check(8L, "chat");
        assertThatThrownBy(this::ask).isInstanceOf(BizException.class);
        assertThat(onlyLog()).contains("stage=RATE_LIMIT reason=RATE_LIMITED", "httpStatus=-");
        verifyNoInteractions(settlements, refunds);
    }

    @Test
    void insufficientPointsDoesNotRefundOrCallTheModel() {
        doThrow(new BizException(40902, "private-balance")).when(settlements).begin(8L, "chat-123");
        assertThatThrownBy(this::ask).isInstanceOf(BizException.class);
        assertThat(onlyLog()).contains("stage=POINTS reason=INSUFFICIENT_POINTS code=40902");
        verify(refunds, never()).refundNow(anyLong());
    }

    @Test
    void preservesBothAnswerAndRefundFailures() {
        classify();
        server.expect(requestTo(URL)).andRespond(req -> { throw new HttpTimeoutException("private-response"); });
        var refundError = new IllegalStateException("private-database");
        doThrow(refundError).when(refunds).refundNow(SETTLEMENT_ID);
        assertThatThrownBy(this::ask).isInstanceOfSatisfying(BizException.class, error -> {
            assertThat(error.getCode()).isEqualTo(AiChatService.CHAT_REFUND_FAILED);
            assertThat(AiChatError.from(error)).isEqualTo(AiChatError.REFUND_FAILED);
            assertThat(error.getMessage()).doesNotContain("private-database");
        });
        assertThat(logs.list).hasSize(2);
        assertThat(logs.list.get(0).getFormattedMessage()).contains("stage=ANSWER reason=READ_TIMEOUT");
        assertThat(logs.list.get(1).getFormattedMessage()).contains("stage=REFUND reason=INTERNAL_ERROR");
    }

    @Test
    void teaLookupFailureIsSeparateFromCallingDeepSeek() {
        classify();
        var error = new IllegalStateException("private-database");
        when(teas.findEnabledNamesInQuestion("private-question")).thenThrow(error);
        assertThatThrownBy(this::ask).isSameAs(error);
        assertThat(onlyLog()).contains("stage=CONTEXT reason=INTERNAL_ERROR", "type=IllegalStateException");
        verify(refunds).refundNow(SETTLEMENT_ID);
    }

    @Test
    void interruptedStreamIsNotAClassificationFailure() {
        classify();
        server.expect(requestTo(URL)).andRespond(withSuccess("data: {}\n\n", MediaType.TEXT_EVENT_STREAM));
        assertThatThrownBy(this::ask).isInstanceOf(BizException.class);
        assertThat(onlyLog()).contains("stage=ANSWER reason=STREAM_INTERRUPTED");
    }

    @Test
    void clientDisconnectRequiresManualReviewWithoutRefund() {
        classify();
        streamAnswer();
        Consumer<String> disconnected = chunk -> { throw new IllegalStateException("private-client"); };
        assertThatThrownBy(() -> chat.stream(8L, request, disconnected)).isInstanceOf(IllegalStateException.class);
        assertThat(onlyLog()).contains("stage=DELIVERY");
        verify(settlements).markDeliveryUncertain(eq(SETTLEMENT_ID), eq("attempt-token"), any(String.class));
        verify(refunds, never()).refundNow(anyLong());
    }

    @Test
    void answerRetriesOnceUsingTheSameCatalogAndCharge() {
        classify();
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        streamAnswer();
        StringBuilder reply = new StringBuilder();
        chat.stream(8L, request, reply::append);
        assertThat(reply.toString()).isEqualTo("private-reply");
        verify(teas).findEnabledNamesInQuestion("private-question");
        verify(limiter).check(8L, "chat");
        verify(settlements).begin(8L, "chat-123");
        verify(settlements).markSuccess(eq(SETTLEMENT_ID), eq("attempt-token"));
        verify(refunds, never()).refundNow(anyLong());
        assertThat(logs.list).isEmpty();
    }

    @Test
    void invalidClassificationThenSuccessLeavesNoRetryForAnAnswer503() {
        server.expect(requestTo(URL)).andRespond(withSuccess(completion("invalid"), MediaType.APPLICATION_JSON));
        classify();
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        assertThatThrownBy(this::ask).isInstanceOf(DeepSeekException.class);
        verify(settlements).begin(8L, "chat-123");
        verify(settlements).failBeforeDelivery(eq(SETTLEMENT_ID), eq("attempt-token"), any(String.class));
        verify(refunds).refundNow(SETTLEMENT_ID);
        assertThat(onlyLog()).contains("stage=ANSWER reason=UPSTREAM_HTTP", "httpStatus=503");
    }

    @Test
    void successfulChatDoesNotLogQuestionsOrAnswers() {
        classify();
        streamAnswer();
        ask();
        assertThat(logs.list).isEmpty();
        verify(refunds, never()).refundNow(anyLong());
    }

    private void ask() {
        chat.stream(8L, request, ignored -> {});
    }

    private String onlyLog() {
        assertThat(logs.list).hasSize(1);
        return logs.list.get(0).getFormattedMessage();
    }

    private String completion(String text) {
        return mapper.writeValueAsString(Map.of("choices", List.of(Map.of("message", Map.of("content", text)))));
    }

    private void classify() {
        var result = new TeaQuestionClassifier.Result(TeaQuestionClassifier.Scope.IN_SCOPE,
                TeaQuestionClassifier.Intent.BREW_GUIDE, null, "private-question");
        server.expect(requestTo(URL)).andRespond(withSuccess(completion(mapper.writeValueAsString(result)),
                MediaType.APPLICATION_JSON));
    }

    private void streamAnswer() {
        String body = "data: {\"choices\":[{\"delta\":{\"content\":\"private-reply\"}}]}\n\ndata: [DONE]\n\n";
        server.expect(requestTo(URL)).andRespond(withSuccess(body, MediaType.TEXT_EVENT_STREAM));
    }
}
