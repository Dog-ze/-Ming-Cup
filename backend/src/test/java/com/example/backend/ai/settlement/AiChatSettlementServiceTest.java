package com.example.backend.ai.settlement;

import com.example.backend.common.BizException;
import com.example.backend.entity.AiChatSettlement;
import com.example.backend.mapper.AiChatSettlementMapper;
import com.example.backend.point.PointProperties;
import com.example.backend.point.PointService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiChatSettlementServiceTest {
    private static final long USER_ID = 42L;
    private static final String REQUEST_ID = "chat_request_001";

    @Mock AiChatSettlementMapper mapper;
    @Mock PointService pointService;

    private PointProperties pointProperties;
    private AiChatSettlementProperties properties;
    private AiChatSettlementService service;

    @BeforeEach
    void setUp() {
        pointProperties = new PointProperties();
        pointProperties.setChatCost(10);
        properties = new AiChatSettlementProperties();
        service = new AiChatSettlementService(mapper, pointService, pointProperties, properties);
    }

    @Test
    void beginPersistsProcessingRecordThenDeductsTheExactConfiguredPrice() {
        when(mapper.insert(any(AiChatSettlement.class))).thenAnswer(invocation -> {
            AiChatSettlement inserted = invocation.getArgument(0);
            inserted.setId(777L);
            return 1;
        });
        pointProperties.setChatCost(12);

        AiChatSettlementService.Lease lease = service.begin(USER_ID, REQUEST_ID);

        ArgumentCaptor<AiChatSettlement> inserted = ArgumentCaptor.forClass(AiChatSettlement.class);
        InOrder order = inOrder(mapper, pointService);
        order.verify(mapper).insert(inserted.capture());
        order.verify(pointService).deductChatForSettlement(USER_ID, REQUEST_ID, 12, 777L);
        AiChatSettlement row = inserted.getValue();
        assertEquals(777L, row.getId());
        assertEquals(USER_ID, row.getUserId());
        assertEquals(REQUEST_ID, row.getRequestId());
        assertEquals(12, row.getChargedPoints());
        assertEquals(AiChatSettlementStatus.PROCESSING.name(), row.getStatus());
        assertEquals(0, row.getRetryCount());
        assertNotNull(row.getAttemptToken());
        assertNotNull(row.getCreatedAt());
        assertEquals(row.getCreatedAt(), row.getUpdatedAt());
        assertEquals(777L, lease.settlementId());
        assertEquals(row.getAttemptToken(), lease.token());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "has space", "中文编号", "bad:id"})
    void beginRejectsInvalidRequestIdsBeforeTouchingTheDatabase(String requestId) {
        assertThrows(IllegalArgumentException.class, () -> service.begin(USER_ID, requestId));
        verifyNoInteractions(mapper, pointService);
    }

    @Test
    void beginRejectsAnOversizedRequestId() {
        assertThrows(IllegalArgumentException.class, () -> service.begin(USER_ID, "x".repeat(65)));
        verifyNoInteractions(mapper, pointService);
    }

    @ParameterizedTest
    @ValueSource(longs = {0L, -1L})
    void beginRejectsInvalidUsers(long userId) {
        assertThrows(IllegalArgumentException.class, () -> service.begin(userId, REQUEST_ID));
        verifyNoInteractions(mapper, pointService);
    }

    @Test
    void beginRejectsANonPositivePriceBeforeTouchingTheDatabase() {
        pointProperties.setChatCost(0);
        assertThrows(IllegalStateException.class, () -> service.begin(USER_ID, REQUEST_ID));
        verifyNoInteractions(mapper, pointService);
    }

    @Test
    void beginMapsADuplicateSettlementToTheIdempotentBusinessErrorWithoutChargingAgain() {
        when(mapper.insert(any(AiChatSettlement.class))).thenThrow(new DuplicateKeyException("duplicate request"));

        BizException error = assertThrows(BizException.class, () -> service.begin(USER_ID, REQUEST_ID));

        assertEquals(PointService.CHAT_REQUEST_ALREADY_ACCEPTED, error.getCode());
        verifyNoInteractions(pointService);
    }

    @Test
    void beginMapsADuplicateDebitKeyToTheSameBusinessError() {
        when(mapper.insert(any(AiChatSettlement.class))).thenAnswer(invocation -> {
            AiChatSettlement inserted = invocation.getArgument(0);
            inserted.setId(777L);
            return 1;
        });
        when(pointService.deductChatForSettlement(USER_ID, REQUEST_ID, 10, 777L))
                .thenThrow(new DuplicateKeyException("duplicate debit"));

        BizException error = assertThrows(BizException.class, () -> service.begin(USER_ID, REQUEST_ID));

        assertEquals(PointService.CHAT_REQUEST_ALREADY_ACCEPTED, error.getCode());
        verify(pointService).deductChatForSettlement(USER_ID, REQUEST_ID, 10, 777L);
    }

    @Test
    void beginPropagatesInsufficientPointsAsARollbackSignal() {
        when(mapper.insert(any(AiChatSettlement.class))).thenAnswer(invocation -> {
            AiChatSettlement inserted = invocation.getArgument(0);
            inserted.setId(777L);
            return 1;
        });
        BizException insufficient = new BizException(40001, "积分不足");
        when(pointService.deductChatForSettlement(USER_ID, REQUEST_ID, 10, 777L)).thenThrow(insufficient);

        BizException thrown = assertThrows(BizException.class, () -> service.begin(USER_ID, REQUEST_ID));

        assertEquals(insufficient, thrown);
        assertEquals(40001, thrown.getCode());
    }

    @Test
    void beginRefusesToDeductWhenMybatisDidNotReturnAnId() {
        when(mapper.insert(any(AiChatSettlement.class))).thenReturn(1);
        assertThrows(IllegalStateException.class, () -> service.begin(USER_ID, REQUEST_ID));
        verifyNoInteractions(pointService);
    }

    @Test
    void deliveryTransitionsUseTheLeaseTokenAndSafeReason() {
        String longReason = "原因".repeat(400);
        when(mapper.markDeliveryStarted(eq(7L), eq("token"), any(LocalDateTime.class))).thenReturn(1);
        when(mapper.markDeliveryDone(eq(7L), eq("token"), any(LocalDateTime.class))).thenReturn(1);
        when(mapper.markSuccess(eq(7L), eq("token"), any(LocalDateTime.class))).thenReturn(1);
        when(mapper.markDeliveryUncertain(eq(7L), eq("token"), anyString(), any(LocalDateTime.class))).thenReturn(1);
        when(mapper.failBeforeDelivery(eq(7L), eq("token"), anyString(), any(LocalDateTime.class))).thenReturn(1);

        assertTrue(service.markDeliveryStarted(7L, "token"));
        assertTrue(service.markDeliveryDone(7L, "token"));
        assertTrue(service.markSuccess(7L, "token"));
        assertTrue(service.markDeliveryUncertain(7L, "token", longReason));
        assertTrue(service.failBeforeDelivery(7L, "token", " 模型失败 "));

        ArgumentCaptor<String> uncertainReason = ArgumentCaptor.forClass(String.class);
        verify(mapper).markDeliveryUncertain(eq(7L), eq("token"), uncertainReason.capture(), any(LocalDateTime.class));
        assertEquals(500, uncertainReason.getValue().codePointCount(0, uncertainReason.getValue().length()));
        verify(mapper).failBeforeDelivery(eq(7L), eq("token"), eq("模型失败"), any(LocalDateTime.class));
    }

    @Test
    void doneTransitionReportsWhenTheTokenOrDeliveryStateNoLongerMatches() {
        when(mapper.markDeliveryDone(eq(7L), eq("stale-token"), any(LocalDateTime.class))).thenReturn(0);

        assertTrue(!service.markDeliveryDone(7L, "stale-token"));
    }

    @Test
    void deliveryAcknowledgmentMarksOnlyTheCurrentUsersDoneRecordAndNeverRequiresAnInternalToken() {
        when(mapper.markSuccessAcknowledged(eq(USER_ID), eq(REQUEST_ID), any(LocalDateTime.class))).thenReturn(1);

        assertTrue(service.acknowledgeDelivery(USER_ID, REQUEST_ID));

        verify(mapper).markSuccessAcknowledged(eq(USER_ID), eq(REQUEST_ID), any(LocalDateTime.class));
        verify(mapper, never()).findByUserAndRequest(anyLong(), anyString());
        verifyNoInteractions(pointService);
    }

    @Test
    void repeatedDeliveryAcknowledgmentIsIdempotentOnlyForAnAlreadySuccessfulRow() {
        when(mapper.markSuccessAcknowledged(eq(USER_ID), eq(REQUEST_ID), any(LocalDateTime.class))).thenReturn(0);
        AiChatSettlement row = new AiChatSettlement();
        row.setStatus(AiChatSettlementStatus.SUCCESS.name());
        when(mapper.findByUserAndRequest(USER_ID, REQUEST_ID)).thenReturn(row);

        assertTrue(service.acknowledgeDelivery(USER_ID, REQUEST_ID));
    }

    @Test
    void acknowledgmentWaitsForAnInFlightDoneMarkerCommitInsteadOfReportingAFalseNegative() {
        when(mapper.markSuccessAcknowledged(eq(USER_ID), eq(REQUEST_ID), any(LocalDateTime.class))).thenReturn(0, 1);
        AiChatSettlement row = new AiChatSettlement();
        row.setStatus(AiChatSettlementStatus.PROCESSING.name());
        row.setDeliveryStartedAt(LocalDateTime.now());
        when(mapper.findByUserAndRequest(USER_ID, REQUEST_ID)).thenReturn(row);

        assertTrue(service.acknowledgeDelivery(USER_ID, REQUEST_ID));

        verify(mapper, times(2)).markSuccessAcknowledged(eq(USER_ID), eq(REQUEST_ID), any(LocalDateTime.class));
        verify(mapper).findByUserAndRequest(USER_ID, REQUEST_ID);
    }

    @Test
    void acknowledgmentKeepsWaitingThroughASlowDoneMarkerCommit() {
        when(mapper.markSuccessAcknowledged(eq(USER_ID), eq(REQUEST_ID), any(LocalDateTime.class)))
                .thenReturn(0, 0, 0, 0, 0, 0, 0, 1);
        AiChatSettlement row = new AiChatSettlement();
        row.setStatus(AiChatSettlementStatus.PROCESSING.name());
        row.setDeliveryStartedAt(LocalDateTime.now());
        when(mapper.findByUserAndRequest(USER_ID, REQUEST_ID)).thenReturn(row);

        assertTrue(service.acknowledgeDelivery(USER_ID, REQUEST_ID));

        verify(mapper, times(8)).markSuccessAcknowledged(eq(USER_ID), eq(REQUEST_ID), any(LocalDateTime.class));
    }

    @Test
    void acknowledgmentCannotRescueARefundedProcessingOrMissingRecord() {
        when(mapper.markSuccessAcknowledged(eq(USER_ID), eq(REQUEST_ID), any(LocalDateTime.class))).thenReturn(0);
        AiChatSettlement row = new AiChatSettlement();

        for (String status : List.of(AiChatSettlementStatus.REFUNDED.name(),
                AiChatSettlementStatus.REFUNDING.name(), AiChatSettlementStatus.REVIEW_REQUIRED.name())) {
            row.setStatus(status);
            when(mapper.findByUserAndRequest(USER_ID, REQUEST_ID)).thenReturn(row);
            assertTrue(!service.acknowledgeDelivery(USER_ID, REQUEST_ID));
        }
        when(mapper.findByUserAndRequest(USER_ID, REQUEST_ID)).thenReturn(null);
        assertTrue(!service.acknowledgeDelivery(USER_ID, REQUEST_ID));
    }

    @Test
    void deliveryAcknowledgmentRejectsInvalidIdentifiersBeforeQueryingTheDatabase() {
        for (String requestId : new String[]{null, "", " ", "bad:id", "中文", "x".repeat(65)}) {
            assertTrue(!service.acknowledgeDelivery(USER_ID, requestId));
            assertTrue(!service.acknowledgeDelivery(USER_ID, requestId));
        }
        assertTrue(!service.acknowledgeDelivery(null, REQUEST_ID));
        assertTrue(!service.acknowledgeDelivery(0L, REQUEST_ID));
        assertTrue(!service.acknowledgeDelivery(-1L, REQUEST_ID));
        verifyNoInteractions(mapper);
    }

    @Test
    void conditionalUpdatesMayReportNoMatchWithoutThrowing() {
        when(mapper.markDeliveryStarted(anyLong(), anyString(), any())).thenReturn(0);
        when(mapper.markSuccess(anyLong(), anyString(), any())).thenReturn(0);
        when(mapper.markDeliveryUncertain(anyLong(), anyString(), anyString(), any())).thenReturn(0);
        when(mapper.failBeforeDelivery(anyLong(), anyString(), anyString(), any())).thenReturn(0);

        assertTrue(!service.markDeliveryStarted(1L, "stale"));
        assertTrue(!service.markSuccess(1L, "stale"));
        assertTrue(!service.markDeliveryUncertain(1L, "stale", "x"));
        assertTrue(!service.failBeforeDelivery(1L, "stale", "x"));
    }

    @Test
    void staleProcessingIsOnlyMarkedForReviewAndCountsOnlyWinningUpdates() {
        LocalDateTime cutoff = LocalDateTime.of(2026, 12, 19, 15, 0, 0);
        when(mapper.selectStaleProcessingIds(cutoff, 2)).thenReturn(List.of(1L, 2L));
        when(mapper.markStaleProcessing(eq(1L), eq(cutoff), eq(AiChatSettlementService.REASON_STALE), any()))
                .thenReturn(1);
        when(mapper.markStaleProcessing(eq(2L), eq(cutoff), eq(AiChatSettlementService.REASON_STALE), any()))
                .thenReturn(0);

        assertEquals(1, service.markStaleProcessingForReview(cutoff, 2));
        assertEquals(0, service.markStaleProcessingForReview(cutoff, 0));
        verify(mapper, times(2)).markStaleProcessing(anyLong(), eq(cutoff), anyString(), any());
    }

    @Test
    void exhaustedRefundsAndExpiredLeasesGoToReviewWithConfiguredBounds() {
        properties.setMaxRefundRetries(3);
        LocalDateTime cutoff = LocalDateTime.of(2026, 12, 19, 14, 0, 0);
        when(mapper.selectExhaustedRefundIds(3, 4)).thenReturn(List.of(5L));
        when(mapper.markRefundExhausted(eq(5L), eq(3), eq(AiChatSettlementService.REASON_REFUND_EXHAUSTED), any()))
                .thenReturn(1);
        when(mapper.selectExpiredRefundingIds(cutoff, 4)).thenReturn(List.of(6L));
        when(mapper.recoverExpiredRefunding(eq(6L), eq(cutoff), eq(3),
                eq(AiChatSettlementService.REASON_LEASE_EXPIRED), any())).thenReturn(1);

        assertEquals(1, service.markExhaustedRefundsForReview(4));
        assertEquals(1, service.recoverExpiredRefunding(cutoff, 4));
        assertEquals(0, service.markExhaustedRefundsForReview(0));
        assertEquals(0, service.recoverExpiredRefunding(cutoff, 0));
    }

    @Test
    void dueRefundQueryUsesConfiguredRetryLimitAndRejectsANonPositiveLimit() {
        properties.setMaxRefundRetries(5);
        LocalDateTime now = LocalDateTime.of(2026, 12, 19, 15, 0, 0);
        when(mapper.selectDueRefundIds(now, 5, 10)).thenReturn(List.of(9L));
        assertEquals(List.of(9L), service.findDueRefundIds(now, 10));
        assertEquals(List.of(), service.findDueRefundIds(now, 0));
        verify(mapper, never()).selectDueRefundIds(now, 5, 0);
    }

    @Test
    void claimRefundReturnsTheCommittedRowDataOnlyWhenTheConditionalClaimWins() {
        properties.setMaxRefundRetries(5);
        when(mapper.claimRefund(eq(9L), any(LocalDateTime.class), eq(5))).thenReturn(1);
        AiChatSettlement row = new AiChatSettlement();
        row.setId(9L);
        row.setUserId(USER_ID);
        row.setRequestId(REQUEST_ID);
        row.setChargedPoints(10);
        row.setStatus(AiChatSettlementStatus.REFUNDING.name());
        row.setRetryCount(1);
        when(mapper.selectById(9L)).thenReturn(row);

        AiChatSettlementService.RefundClaim claim = service.claimRefund(9L);

        assertNotNull(claim);
        assertEquals(9L, claim.settlementId());
        assertEquals(USER_ID, claim.userId());
        assertEquals(REQUEST_ID, claim.requestId());
        assertEquals(10, claim.chargedPoints());
        assertEquals(1, claim.retryCount());
    }

    @Test
    void claimRefundReturnsNullWhenAnotherWorkerWonOrTheRowIsNotDue() {
        when(mapper.claimRefund(eq(9L), any(LocalDateTime.class), anyInt())).thenReturn(0);
        assertNull(service.claimRefund(9L));
        verify(mapper, never()).selectById(anyLong());
    }

    @Test
    void claimRefundRejectsAnInconsistentPostClaimState() {
        when(mapper.claimRefund(eq(9L), any(LocalDateTime.class), anyInt())).thenReturn(1);
        AiChatSettlement row = new AiChatSettlement();
        row.setId(9L);
        row.setStatus(AiChatSettlementStatus.REFUND_PENDING.name());
        when(mapper.selectById(9L)).thenReturn(row);
        assertThrows(IllegalStateException.class, () -> service.claimRefund(9L));
    }
}
