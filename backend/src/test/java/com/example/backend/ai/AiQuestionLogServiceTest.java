package com.example.backend.ai;

import com.example.backend.entity.AiQuestionLog;
import com.example.backend.enums.AiQuestionStatus;
import com.example.backend.mapper.AiQuestionLogMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AiQuestionLogServiceTest {
    private final AiQuestionLogMapper mapper = mock(AiQuestionLogMapper.class);
    private final AiQuestionLogService logs = new AiQuestionLogService(mapper);
    private final TeaQuestionClassifier.Result result = new TeaQuestionClassifier.Result(
            TeaQuestionClassifier.Scope.IN_SCOPE, TeaQuestionClassifier.Intent.BREW_GUIDE, "西湖龙井", "private-query");

    @BeforeEach
    void setup() {
        when(mapper.createLog(any())).thenAnswer(invocation -> {
            AiQuestionLog row = invocation.getArgument(0);
            row.setId(100L);
            return 1;
        });
        when(mapper.updateProgress(any())).thenReturn(1);
    }

    @AfterEach
    void stop() {
        logs.shutdown();
    }

    private List<AiQuestionLog> updates(int count) {
        logs.shutdown();
        var rows = ArgumentCaptor.forClass(AiQuestionLog.class);
        verify(mapper, times(count)).updateProgress(rows.capture());
        return rows.getAllValues();
    }

    @Test
    void actualRetryIsWrittenBeforeFinalStatus() {
        when(mapper.recordRetry(100L, "ANSWER", "CONNECT_TIMEOUT", 5060L, 500)).thenReturn(1);
        var ticket = logs.start(8L, "retry", System.nanoTime());
        logs.retried(ticket, new AiChatRetry.RetryInfo(AiFailureLog.Stage.ANSWER, "CONNECT_TIMEOUT", 5060L, 500));
        logs.finish(ticket, result, AiQuestionStatus.SUCCESS, 1);
        logs.shutdown();
        var order = inOrder(mapper);
        order.verify(mapper).createLog(any());
        order.verify(mapper).recordRetry(100L, "ANSWER", "CONNECT_TIMEOUT", 5060L, 500);
        order.verify(mapper).updateProgress(argThat(row -> row.getErrorCode() == null && row.getRetryCount() == 1));
    }

    @Test
    void snapshotsAreOrderedAndDoNotIncludeQuestionText() {
        var ticket = logs.start(8L, "one", System.nanoTime() - TimeUnit.SECONDS.toNanos(2));
        logs.classified(ticket, result, 0);
        logs.finish(ticket, result, AiQuestionStatus.SUCCESS, 1);
        var rows = updates(2);
        var created = ArgumentCaptor.forClass(AiQuestionLog.class);
        verify(mapper).createLog(created.capture());
        assertThat(created.getValue()).extracting("userId", "requestId", "status", "retryCount")
                .containsExactly(8L, "one", "PROCESSING", 0);
        assertThat(rows.get(0)).extracting("id", "scope", "intent", "teaName", "status", "durationMs")
                .containsExactly(100L, "IN_SCOPE", "BREW_GUIDE", "西湖龙井", "PROCESSING", null);
        assertThat(rows.get(1)).extracting("id", "status", "retryCount", "errorCode")
                .containsExactly(100L, "SUCCESS", 1, null);
        assertThat(rows.get(1).getDurationMs()).isGreaterThanOrEqualTo(2000L);
        assertThat(rows.toString()).doesNotContain("private-query");
    }

    @Test
    void failedClassificationKeepsOnlySafeReason() {
        var ticket = logs.start(8L, "failure", System.nanoTime());
        logs.failed(ticket, null, AiQuestionStatus.FAILED, 1, AiFailureLog.Stage.CLASSIFY,
                new DeepSeekException("CONNECT_TIMEOUT", "private-message"));
        var row = updates(1).get(0);
        assertThat(row).extracting("scope", "intent", "teaName", "status", "retryCount", "errorStage", "errorCode")
                .containsExactly(null, null, null, "FAILED", 1, "CLASSIFY", "CONNECT_TIMEOUT");
        assertThat(row.toString()).doesNotContain("private-message");
    }

    @Test
    void invalidRecommendationRetainsItsOwnErrorCode() {
        var ticket = logs.start(8L, "recommendation", System.nanoTime());
        logs.failed(ticket, result, AiQuestionStatus.FAILED, 0, AiFailureLog.Stage.ANSWER,
                new DeepSeekException("INVALID_RECOMMENDATION", "private-message"));
        assertThat(updates(1).get(0).getErrorCode()).isEqualTo("INVALID_RECOMMENDATION");
    }

    @Test
    void httpFailureKeepsStatusAndClassification() {
        var ticket = logs.start(8L, "http", System.nanoTime());
        logs.failed(ticket, result, AiQuestionStatus.FAILED, 1, AiFailureLog.Stage.ANSWER, DeepSeekException.http(503));
        assertThat(updates(1).get(0)).extracting("teaName", "errorStage", "errorCode")
                .containsExactly("西湖龙井", "ANSWER", "UPSTREAM_HTTP_503");
    }

    @Test
    void duplicateCannotOverwriteExistingLog() {
        doThrow(new DuplicateKeyException("private")).when(mapper).createLog(any());
        var ticket = logs.start(8L, "duplicate", System.nanoTime());
        logs.classified(ticket, result, 0);
        logs.finish(ticket, result, AiQuestionStatus.SUCCESS, 0);
        updates(0);
    }

    @Test
    void finalUpdateRetainsClassificationAfterIntermediateWriteFailure() {
        when(mapper.updateProgress(any())).thenThrow(new RuntimeException("private")).thenReturn(1);
        var ticket = logs.start(8L, "recover", System.nanoTime());
        logs.classified(ticket, result, 0);
        logs.finish(ticket, result, AiQuestionStatus.SUCCESS, 0);
        assertThat(updates(2).get(1)).extracting("scope", "intent", "teaName", "status")
                .containsExactly("IN_SCOPE", "BREW_GUIDE", "西湖龙井", "SUCCESS");
    }

    @Test
    void refundFailureDoesNotPersistExceptionText() {
        var ticket = logs.start(8L, "refund", System.nanoTime());
        logs.failed(ticket, result, AiQuestionStatus.REFUND_FAILED, 0, AiFailureLog.Stage.REFUND,
                new RuntimeException("private-message"));
        assertThat(updates(1).get(0)).extracting("status", "errorStage", "errorCode")
                .containsExactly("REFUND_FAILED", "REFUND", "INTERNAL_ERROR");
    }

    @Test
    void rejectedTasksNeverFallBackToRequestThread() {
        logs.shutdown();
        var ticket = logs.start(8L, "rejected", System.nanoTime());
        logs.finish(ticket, result, AiQuestionStatus.SUCCESS, 0);
        verifyNoInteractions(mapper);
    }
}
