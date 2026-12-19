package com.example.backend.ai;

import com.example.backend.ai.AiFailureLog.Stage;
import com.example.backend.ai.settlement.AiChatSettlementService;
import com.example.backend.enums.AiQuestionStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiChatAttemptTest {
    private static final long SETTLEMENT_ID = 10L;
    private static final String TOKEN = "attempt-token";

    @Mock AiChatSettlementService settlementService;
    @Mock AiQuestionLogService questionLogs;
    @Mock AiQuestionLogService.Ticket ticket;
    @Mock TeaQuestionClassifier.Result classification;

    private AiChatAttempt attempt;

    @BeforeEach
    void setUp() {
        AiChatSettlementService.Lease lease = new AiChatSettlementService.Lease(SETTLEMENT_ID, TOKEN);
        attempt = new AiChatAttempt(lease, settlementService, questionLogs, ticket, classification,
                AiQuestionStatus.SUCCESS, 2, null, new AiFailureLog("request-1", Stage.VALIDATE));
    }

    @Test
    void completeMarksSuccessOnceAndLaterUncertainCallbackIsIgnored() {
        lenient().when(settlementService.markSuccess(SETTLEMENT_ID, TOKEN)).thenReturn(true);

        attempt.complete();
        attempt.complete();
        attempt.markDeliveryUncertain(new RuntimeException("client disconnected after done"));

        verify(settlementService, times(1)).markSuccess(SETTLEMENT_ID, TOKEN);
        verify(settlementService, never()).markDeliveryUncertain(anyLong(), anyString(), anyString());
        verify(questionLogs, times(1)).finish(ticket, classification, AiQuestionStatus.SUCCESS, 2);
        verify(questionLogs, never()).failed(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any());
    }

    @Test
    void rejectedSuccessTransitionBecomesUncertainAndIsNeverRefunded() {
        lenient().when(settlementService.markSuccess(SETTLEMENT_ID, TOKEN)).thenReturn(false);

        attempt.complete();

        verify(settlementService).markDeliveryUncertain(SETTLEMENT_ID, TOKEN, AiChatAttempt.REASON_SUCCESS_NOT_ACCEPTED);
        verify(questionLogs).failed(eq(ticket), eq(classification), eq(AiQuestionStatus.FAILED), eq(2),
                eq(Stage.DELIVERY), any(IllegalStateException.class));
        verify(questionLogs, never()).finish(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void databaseFailureWhileMarkingSuccessDoesNotClaimSuccessOrRefund() {
        when(settlementService.markSuccess(SETTLEMENT_ID, TOKEN))
                .thenThrow(new DataAccessResourceFailureException("database unavailable"));

        attempt.complete();

        verify(settlementService, never()).markDeliveryUncertain(anyLong(), anyString(), anyString());
        verify(questionLogs).failed(eq(ticket), eq(classification), eq(AiQuestionStatus.FAILED), eq(2),
                eq(Stage.DELIVERY), any(IllegalStateException.class));
        verify(questionLogs, never()).finish(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void deliveryUncertaintyCallbackMarksReviewAndIgnoresLateCompletion() {
        RuntimeException failure = new IllegalStateException("done write failed");

        attempt.markDeliveryUncertain(failure);
        attempt.markDeliveryUncertain(new RuntimeException("second failure"));
        attempt.complete();

        verify(settlementService, times(1)).markDeliveryUncertain(SETTLEMENT_ID, TOKEN, AiChatAttempt.REASON_DONE_FAILED);
        verify(settlementService, never()).markSuccess(anyLong(), anyString());
        verify(questionLogs, times(1)).failed(ticket, classification, AiQuestionStatus.FAILED, 2, Stage.DELIVERY, failure);
    }

    @Test
    void databaseFailureWhileRecordingUncertaintyIsContainedForTheStaleJob() {
        when(settlementService.markDeliveryUncertain(eq(SETTLEMENT_ID), eq(TOKEN), anyString()))
                .thenThrow(new DataAccessResourceFailureException("database unavailable"));

        attempt.markDeliveryUncertain(new IllegalStateException("stream broke"));

        verify(settlementService).markDeliveryUncertain(SETTLEMENT_ID, TOKEN, AiChatAttempt.REASON_DONE_FAILED);
        verify(questionLogs).failed(eq(ticket), eq(classification), eq(AiQuestionStatus.FAILED), eq(2),
                eq(Stage.DELIVERY), any(IllegalStateException.class));
    }

    @Test
    void finishDeliveryRecordsDoneOnceButLeavesSuccessToTheClientAcknowledgment() {
        when(settlementService.markDeliveryDone(SETTLEMENT_ID, TOKEN)).thenReturn(true);

        attempt.finishDelivery();
        attempt.finishDelivery();
        attempt.complete();
        attempt.markDeliveryUncertain(new RuntimeException("late disconnect"));

        verify(settlementService, times(1)).markDeliveryDone(SETTLEMENT_ID, TOKEN);
        verify(settlementService, never()).markSuccess(anyLong(), anyString());
        verify(settlementService, never()).markDeliveryUncertain(anyLong(), anyString(), anyString());
        verify(questionLogs, times(1)).finish(ticket, classification, AiQuestionStatus.SUCCESS, 2);
        verify(questionLogs, never()).failed(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(), any(), any());
    }

    @Test
    void rejectedDoneMarkerBecomesUncertainInsteadOfSuccessOrRefund() {
        when(settlementService.markDeliveryDone(SETTLEMENT_ID, TOKEN)).thenReturn(false);

        attempt.finishDelivery();

        verify(settlementService).markDeliveryUncertain(SETTLEMENT_ID, TOKEN, AiChatAttempt.REASON_DONE_NOT_RECORDED);
        verify(settlementService, never()).markSuccess(anyLong(), anyString());
        verify(questionLogs, never()).finish(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
        verify(questionLogs).failed(eq(ticket), eq(classification), eq(AiQuestionStatus.FAILED), eq(2),
                eq(Stage.DELIVERY), any(IllegalStateException.class));
    }

    @Test
    void databaseFailureWhileRecordingDoneDoesNotClaimSuccessOrForceARefund() {
        when(settlementService.markDeliveryDone(SETTLEMENT_ID, TOKEN))
                .thenThrow(new DataAccessResourceFailureException("database unavailable"));

        attempt.finishDelivery();

        verify(settlementService, never()).markDeliveryUncertain(anyLong(), anyString(), anyString());
        verify(settlementService, never()).markSuccess(anyLong(), anyString());
        verify(questionLogs, never()).finish(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
        verify(questionLogs).failed(eq(ticket), eq(classification), eq(AiQuestionStatus.FAILED), eq(2),
                eq(Stage.DELIVERY), any(IllegalStateException.class));
    }
}
