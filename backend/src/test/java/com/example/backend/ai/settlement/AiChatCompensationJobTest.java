package com.example.backend.ai.settlement;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiChatCompensationJobTest {
    @Mock AiChatSettlementService settlementService;
    @Mock AiChatRefundService refundService;

    private AiChatSettlementProperties properties;
    private AiChatCompensationJob job;

    @BeforeEach
    void setUp() {
        properties = new AiChatSettlementProperties();
        job = new AiChatCompensationJob(settlementService, refundService, properties);
    }

    @Test
    void runsRecoveryPhasesInOrderAndSpendsTheSharedBatchBudget() {
        when(settlementService.markStaleProcessingForReview(any(LocalDateTime.class), eq(38))).thenReturn(2);
        when(settlementService.markExhaustedRefundsForReview(36)).thenReturn(1);
        when(settlementService.recoverExpiredRefunding(any(LocalDateTime.class), eq(35))).thenReturn(3);
        when(settlementService.findDueRefundIds(any(LocalDateTime.class), eq(44))).thenReturn(List.of(100L, 101L));

        job.compensate();

        InOrder order = inOrder(settlementService, refundService);
        order.verify(settlementService).markStaleProcessingForReview(any(LocalDateTime.class), eq(38));
        order.verify(settlementService).markExhaustedRefundsForReview(36);
        order.verify(settlementService).recoverExpiredRefunding(any(LocalDateTime.class), eq(35));
        order.verify(settlementService).findDueRefundIds(any(LocalDateTime.class), eq(44));
        order.verify(refundService).refundNow(100L);
        order.verify(refundService).refundNow(101L);
    }

    @Test
    void configuredBatchIsCappedAtFiftyRowsAndStillReservesRefundBudget() {
        properties.setBatchSize(200);
        when(settlementService.markStaleProcessingForReview(any(LocalDateTime.class), eq(38))).thenReturn(38);

        job.compensate();

        verify(settlementService).markStaleProcessingForReview(any(LocalDateTime.class), eq(38));
        verify(settlementService, never()).markExhaustedRefundsForReview(anyInt());
        verify(settlementService, never()).recoverExpiredRefunding(any(), anyInt());
        verify(settlementService).findDueRefundIds(any(LocalDateTime.class), eq(12));
        verifyNoInteractions(refundService);
    }

    @Test
    void queueMaintenanceNeverStarvesAFundedRefund() {
        properties.setBatchSize(8);
        when(settlementService.markStaleProcessingForReview(any(LocalDateTime.class), eq(6))).thenReturn(6);
        when(settlementService.findDueRefundIds(any(LocalDateTime.class), eq(2))).thenReturn(List.of(31L, 32L));

        job.compensate();

        verify(settlementService, never()).markExhaustedRefundsForReview(anyInt());
        verify(settlementService, never()).recoverExpiredRefunding(any(), anyInt());
        verify(settlementService).findDueRefundIds(any(LocalDateTime.class), eq(2));
        verify(refundService).refundNow(31L);
        verify(refundService).refundNow(32L);
    }

    @Test
    void maintenanceFailureStillLeavesTheRefundReserveAvailable() {
        properties.setBatchSize(8);
        when(settlementService.markStaleProcessingForReview(any(LocalDateTime.class), eq(6)))
                .thenThrow(new RuntimeException("stale query failed"));
        when(settlementService.markExhaustedRefundsForReview(6)).thenReturn(6);
        when(settlementService.findDueRefundIds(any(LocalDateTime.class), eq(2))).thenReturn(List.of(40L));

        job.compensate();

        verify(settlementService, never()).recoverExpiredRefunding(any(), anyInt());
        verify(settlementService).findDueRefundIds(any(LocalDateTime.class), eq(2));
        verify(refundService).refundNow(40L);
    }

    @Test
    void unusedMaintenanceBudgetCanBeSpentOnDueRefunds() {
        properties.setBatchSize(8);
        when(settlementService.findDueRefundIds(any(LocalDateTime.class), eq(8))).thenReturn(List.of(51L));

        job.compensate();

        verify(settlementService).markStaleProcessingForReview(any(LocalDateTime.class), eq(6));
        verify(settlementService).markExhaustedRefundsForReview(6);
        verify(settlementService).recoverExpiredRefunding(any(LocalDateTime.class), eq(6));
        verify(settlementService).findDueRefundIds(any(LocalDateTime.class), eq(8));
        verify(refundService).refundNow(51L);
    }

    @Test
    void singleRowBatchStillServicesAFundedRefundWithoutRunningMaintenance() {
        properties.setBatchSize(1);
        when(settlementService.findDueRefundIds(any(LocalDateTime.class), eq(1))).thenReturn(List.of(77L));

        job.compensate();

        verify(settlementService, never()).markStaleProcessingForReview(any(), anyInt());
        verify(settlementService, never()).markExhaustedRefundsForReview(anyInt());
        verify(settlementService, never()).recoverExpiredRefunding(any(), anyInt());
        verify(settlementService).findDueRefundIds(any(LocalDateTime.class), eq(1));
        verify(refundService).refundNow(77L);
    }

    @Test
    void nonPositiveBatchDisablesTheRunInsteadOfProcessingOneRow() {
        properties.setBatchSize(0);

        job.compensate();

        verifyNoInteractions(settlementService, refundService);
    }

    @Test
    void phaseFailuresAreIsolatedAndOneRefundFailureDoesNotStopTheNext() {
        properties.setBatchSize(3);
        when(settlementService.markStaleProcessingForReview(any(LocalDateTime.class), eq(2)))
                .thenThrow(new RuntimeException("stale query failed"));
        when(settlementService.markExhaustedRefundsForReview(2)).thenReturn(1);
        when(settlementService.recoverExpiredRefunding(any(LocalDateTime.class), eq(1)))
                .thenThrow(new RuntimeException("lease query failed"));
        when(settlementService.findDueRefundIds(any(LocalDateTime.class), eq(2))).thenReturn(List.of(5L, 6L));
        when(refundService.refundNow(5L)).thenThrow(new RuntimeException("first refund failed"));

        job.compensate();

        verify(settlementService).markStaleProcessingForReview(any(LocalDateTime.class), eq(2));
        verify(settlementService).markExhaustedRefundsForReview(2);
        verify(settlementService).recoverExpiredRefunding(any(LocalDateTime.class), eq(1));
        verify(settlementService).findDueRefundIds(any(LocalDateTime.class), eq(2));
        verify(refundService).refundNow(5L);
        verify(refundService).refundNow(6L);
    }

    @Test
    void dueRefundQueryFailureIsContainedByTheJob() {
        when(settlementService.findDueRefundIds(any(LocalDateTime.class), eq(50)))
                .thenThrow(new RuntimeException("database is temporarily unavailable"));

        job.compensate();

        verifyNoInteractions(refundService);
    }
}
