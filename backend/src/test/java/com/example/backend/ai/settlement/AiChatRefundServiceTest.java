package com.example.backend.ai.settlement;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.example.backend.ai.settlement.AiChatRefundService.RefundOutcome;
import com.example.backend.entity.AiChatSettlement;
import com.example.backend.entity.UserPointAccount;
import com.example.backend.entity.UserPointTransaction;
import com.example.backend.mapper.AiChatSettlementMapper;
import com.example.backend.mapper.UserPointAccountMapper;
import com.example.backend.mapper.UserPointTransactionMapper;
import com.example.backend.point.PointType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AiChatRefundServiceTest {
    private static final long SETTLEMENT_ID = 9L;
    private static final long USER_ID = 42L;
    private static final String REQUEST_ID = "chat_request_001";
    private static final String DEBIT_KEY = "ai-chat:42:chat_request_001";
    private static final String REFUND_KEY = "ai-chat-refund:42:chat_request_001";

    @Mock AiChatSettlementMapper settlementMapper;
    @Mock AiChatSettlementService settlementService;
    @Mock UserPointAccountMapper accountMapper;
    @Mock UserPointTransactionMapper transactionMapper;
    @Mock PlatformTransactionManager transactionManager;

    private AiChatSettlementProperties properties;
    private AiChatRefundService service;
    private TransactionStatus transactionStatus;
    private AiChatSettlementStatus outcomeStatus;
    private int outcomeRetryCount;

    @BeforeEach
    void setUp() {
        properties = new AiChatSettlementProperties();
        service = new AiChatRefundService(settlementMapper, settlementService, accountMapper,
                transactionMapper, properties, transactionManager);
    }

    @Test
    void successfulRefundCreditsTheOriginalChargedAmountAndWritesBothAuditRecords() {
        givenTransaction();
        givenClaimAndSettlement(AiChatSettlementStatus.REFUNDING, 1);
        when(transactionMapper.selectOne(anyQuery())).thenReturn(validDebit(), null);
        when(accountMapper.selectById(USER_ID)).thenReturn(account(90), account(100));
        when(accountMapper.increase(USER_ID, 10)).thenReturn(1);
        when(settlementMapper.completeRefund(eq(SETTLEMENT_ID), eq(1), any(LocalDateTime.class))).thenReturn(1);

        assertEquals(RefundOutcome.REFUNDED, service.refundNow(SETTLEMENT_ID));

        verify(accountMapper).createOrLock(USER_ID);
        verify(accountMapper).increase(USER_ID, 10);
        ArgumentCaptor<UserPointTransaction> inserted = ArgumentCaptor.forClass(UserPointTransaction.class);
        verify(transactionMapper).insert(inserted.capture());
        UserPointTransaction refund = inserted.getValue();
        assertEquals(USER_ID, refund.getUserId());
        assertEquals(PointType.AI_CHAT_REFUND.name(), refund.getType());
        assertEquals(10, refund.getChangeAmount());
        assertEquals(100, refund.getBalanceAfter());
        assertEquals(REFUND_KEY, refund.getBusinessKey());
        assertEquals(SETTLEMENT_ID, refund.getRelatedRecordId());
        assertEquals("SUCCESS", refund.getStatus());
        verify(settlementMapper).completeRefund(eq(SETTLEMENT_ID), eq(1), any(LocalDateTime.class));
        verify(transactionManager).commit(transactionStatus);
        verify(transactionManager, never()).rollback(transactionStatus);
    }

    @Test
    void existingValidRefundOnlyRepairsTheSettlementStatusAndNeverCreditsTwice() {
        givenTransaction();
        givenClaimAndSettlement(AiChatSettlementStatus.REFUNDING, 2);
        when(transactionMapper.selectOne(anyQuery())).thenReturn(validDebit(), validRefund());
        when(settlementMapper.completeRefund(eq(SETTLEMENT_ID), eq(2), any(LocalDateTime.class))).thenReturn(1);

        assertEquals(RefundOutcome.REFUNDED, service.refundNow(SETTLEMENT_ID));

        verify(settlementMapper).completeRefund(eq(SETTLEMENT_ID), eq(2), any(LocalDateTime.class));
        verify(accountMapper, never()).createOrLock(anyLong());
        verify(accountMapper, never()).increase(anyLong(), anyInt());
        verify(transactionMapper, never()).insert(any(UserPointTransaction.class));
        verify(transactionManager).commit(transactionStatus);
    }

    @Test
    void alreadyRefundedRecordIsAnIdempotentSuccessWithoutAnyWrite() {
        givenTransaction();
        givenClaimAndSettlement(AiChatSettlementStatus.REFUNDED, 1);

        assertEquals(RefundOutcome.REFUNDED, service.refundNow(SETTLEMENT_ID));

        verify(settlementMapper, never()).completeRefund(anyLong(), anyInt(), any());
        verifyNoInteractions(accountMapper, transactionMapper);
        verify(transactionManager).commit(transactionStatus);
    }

    @Test
    void lostClaimReturnsTheReloadedPendingStatusInsteadOfRefunded() {
        givenTransaction();
        givenClaimAndSettlement(AiChatSettlementStatus.REFUND_PENDING, 1);

        assertEquals(RefundOutcome.PENDING, service.refundNow(SETTLEMENT_ID));

        verifyNoInteractions(accountMapper, transactionMapper);
        verify(settlementMapper, never()).recordRefundFailure(anyLong(), anyInt(), anyInt(), any(), any(), any());
        verify(transactionManager).commit(transactionStatus);
    }

    @Test
    void staleWorkerFencedByNewerRetryCountCannotRecordAFailure() {
        givenTransaction();
        when(settlementService.claimRefund(SETTLEMENT_ID)).thenReturn(claim(1));
        AiChatSettlement locked = settlement(AiChatSettlementStatus.REFUNDING, 2);
        when(settlementMapper.selectByIdForUpdate(SETTLEMENT_ID)).thenReturn(locked);
        outcomeStatus = AiChatSettlementStatus.REFUNDING;
        outcomeRetryCount = 2;
        lenient().when(settlementMapper.selectById(SETTLEMENT_ID)).thenAnswer(call -> settlement(outcomeStatus, outcomeRetryCount));

        assertEquals(RefundOutcome.PENDING, service.refundNow(SETTLEMENT_ID));

        verify(settlementMapper, never()).recordRefundFailure(anyLong(), anyInt(), anyInt(), any(), any(), any());
        verify(settlementMapper, never()).markRefundAnomaly(anyLong(), anyInt(), any(), any());
        verifyNoInteractions(accountMapper, transactionMapper);
        verify(transactionManager).commit(transactionStatus);
    }

    @Test
    void missingDebitStopsAutomaticCompensationWithoutChangingBalance() {
        givenTransaction();
        givenClaimAndSettlement(AiChatSettlementStatus.REFUNDING, 1);
        when(transactionMapper.selectOne(anyQuery())).thenReturn(null);
        when(settlementMapper.markRefundAnomaly(eq(SETTLEMENT_ID), eq(1), any(String.class), any(LocalDateTime.class)))
                .thenAnswer(call -> { outcomeStatus = AiChatSettlementStatus.REVIEW_REQUIRED; return 1; });

        assertEquals(RefundOutcome.REVIEW_REQUIRED, service.refundNow(SETTLEMENT_ID));

        verify(settlementMapper).markRefundAnomaly(eq(SETTLEMENT_ID), eq(1), contains("原始扣分流水"), any());
        verifyNoInteractions(accountMapper);
        verify(transactionMapper, never()).insert(any(UserPointTransaction.class));
        verify(settlementMapper, never()).recordRefundFailure(anyLong(), anyInt(), anyInt(), any(), any(), any());
        verify(transactionManager).commit(transactionStatus);
        verify(transactionManager, never()).rollback(transactionStatus);
    }

    @Test
    void debitWithWrongAmountIsAnAnomalyEvenWhenTheSettlementChargedFieldIsPresent() {
        givenTransaction();
        givenClaimAndSettlement(AiChatSettlementStatus.REFUNDING, 1);
        UserPointTransaction wrongDebit = validDebit();
        wrongDebit.setChangeAmount(-12);
        when(transactionMapper.selectOne(anyQuery())).thenReturn(wrongDebit);
        when(settlementMapper.markRefundAnomaly(eq(SETTLEMENT_ID), eq(1), any(String.class), any(LocalDateTime.class)))
                .thenAnswer(call -> { outcomeStatus = AiChatSettlementStatus.REVIEW_REQUIRED; return 1; });

        assertEquals(RefundOutcome.REVIEW_REQUIRED, service.refundNow(SETTLEMENT_ID));

        verify(settlementMapper).markRefundAnomaly(eq(SETTLEMENT_ID), eq(1), contains("金额不一致"), any());
        verify(accountMapper, never()).increase(anyLong(), anyInt());
    }

    @Test
    void invalidExistingRefundIsAnAnomalyAndNotARepair() {
        givenTransaction();
        givenClaimAndSettlement(AiChatSettlementStatus.REFUNDING, 1);
        UserPointTransaction invalidRefund = validRefund();
        invalidRefund.setChangeAmount(999);
        when(transactionMapper.selectOne(anyQuery())).thenReturn(validDebit(), invalidRefund);
        when(settlementMapper.markRefundAnomaly(eq(SETTLEMENT_ID), eq(1), any(String.class), any(LocalDateTime.class)))
                .thenAnswer(call -> { outcomeStatus = AiChatSettlementStatus.REVIEW_REQUIRED; return 1; });

        assertEquals(RefundOutcome.REVIEW_REQUIRED, service.refundNow(SETTLEMENT_ID));

        verify(settlementMapper).markRefundAnomaly(eq(SETTLEMENT_ID), eq(1), contains("已存在退款流水"), any());
        verify(accountMapper, never()).increase(anyLong(), anyInt());
        verify(transactionMapper, never()).insert(any(UserPointTransaction.class));
    }

    @Test
    void missingAccountIsAnAnomalyInsteadOfSilentlyCreatingOne() {
        givenTransaction();
        givenClaimAndSettlement(AiChatSettlementStatus.REFUNDING, 1);
        when(transactionMapper.selectOne(anyQuery())).thenReturn(validDebit(), null);
        when(accountMapper.selectById(USER_ID)).thenReturn(null);
        when(settlementMapper.markRefundAnomaly(eq(SETTLEMENT_ID), eq(1), any(String.class), any(LocalDateTime.class)))
                .thenAnswer(call -> { outcomeStatus = AiChatSettlementStatus.REVIEW_REQUIRED; return 1; });

        assertEquals(RefundOutcome.REVIEW_REQUIRED, service.refundNow(SETTLEMENT_ID));

        verify(accountMapper, never()).createOrLock(anyLong());
        verify(accountMapper, never()).increase(anyLong(), anyInt());
        verify(settlementMapper).markRefundAnomaly(eq(SETTLEMENT_ID), eq(1), contains("账户不存在"), any());
    }

    @Test
    void failedAccountCreditBecomesAnAnomalyWithoutARefundTransaction() {
        givenTransaction();
        givenClaimAndSettlement(AiChatSettlementStatus.REFUNDING, 1);
        when(transactionMapper.selectOne(anyQuery())).thenReturn(validDebit(), null);
        when(accountMapper.selectById(USER_ID)).thenReturn(account(90));
        when(accountMapper.increase(USER_ID, 10)).thenReturn(0);
        when(settlementMapper.markRefundAnomaly(eq(SETTLEMENT_ID), eq(1), any(String.class), any(LocalDateTime.class)))
                .thenAnswer(call -> { outcomeStatus = AiChatSettlementStatus.REVIEW_REQUIRED; return 1; });

        assertEquals(RefundOutcome.REVIEW_REQUIRED, service.refundNow(SETTLEMENT_ID));

        verify(settlementMapper).markRefundAnomaly(eq(SETTLEMENT_ID), eq(1), contains("未找到可增加的积分账户"), any());
        verify(transactionMapper, never()).insert(any(UserPointTransaction.class));
    }

    @Test
    void databaseFailureDuringCreditRollsBackAndReloadsTheRetryPendingFact() {
        givenTransaction();
        givenClaimAndSettlement(AiChatSettlementStatus.REFUNDING, 1);
        when(transactionMapper.selectOne(anyQuery())).thenReturn(validDebit(), null);
        when(accountMapper.selectById(USER_ID)).thenReturn(account(90), account(100));
        when(accountMapper.increase(USER_ID, 10)).thenReturn(1);
        when(transactionMapper.insert(any(UserPointTransaction.class)))
                .thenThrow(new DataAccessResourceFailureException("insert refund failed"));
        when(settlementMapper.recordRefundFailure(eq(SETTLEMENT_ID), eq(1), eq(5), any(LocalDateTime.class),
                contains("insert refund failed"), any(LocalDateTime.class)))
                .thenAnswer(call -> { outcomeStatus = AiChatSettlementStatus.REFUND_PENDING; return 1; });

        assertEquals(RefundOutcome.PENDING, service.refundNow(SETTLEMENT_ID));

        verify(transactionManager).rollback(transactionStatus);
        verify(transactionManager, never()).commit(transactionStatus);
        verify(settlementMapper, never()).markRefundAnomaly(anyLong(), anyInt(), any(), any());
    }

    @Test
    void fifthFailedAttemptHasNoFurtherRetryTimestampAndReloadsManualReview() {
        givenTransaction();
        givenClaimAndSettlement(AiChatSettlementStatus.REFUNDING, 5);
        when(transactionMapper.selectOne(anyQuery())).thenReturn(validDebit(), null);
        when(accountMapper.selectById(USER_ID)).thenReturn(account(90));
        when(accountMapper.increase(USER_ID, 10)).thenThrow(new DataAccessResourceFailureException("credit failed"));
        when(settlementMapper.recordRefundFailure(eq(SETTLEMENT_ID), eq(5), eq(5), isNull(),
                contains("credit failed"), any(LocalDateTime.class)))
                .thenAnswer(call -> { outcomeStatus = AiChatSettlementStatus.REVIEW_REQUIRED; return 1; });

        assertEquals(RefundOutcome.REVIEW_REQUIRED, service.refundNow(SETTLEMENT_ID));

        verify(transactionManager).rollback(transactionStatus);
    }

    @Test
    void failureToScheduleARetryLeavesTheRecordRefundingForLeaseRecovery() {
        givenTransaction();
        givenClaimAndSettlement(AiChatSettlementStatus.REFUNDING, 2);
        when(transactionMapper.selectOne(anyQuery())).thenThrow(new DataAccessResourceFailureException("read failed"));
        when(settlementMapper.recordRefundFailure(eq(SETTLEMENT_ID), eq(2), eq(5), any(), any(), any()))
                .thenThrow(new DataAccessResourceFailureException("retry record failed"));

        assertEquals(RefundOutcome.PENDING, service.refundNow(SETTLEMENT_ID));

        verify(transactionManager).rollback(transactionStatus);
        verify(settlementMapper).recordRefundFailure(eq(SETTLEMENT_ID), eq(2), eq(5), any(LocalDateTime.class),
                contains("read failed"), any(LocalDateTime.class));
    }

    @Test
    void unclaimableMissingRecordIsUnknownWithoutOpeningARefundTransaction() {
        when(settlementService.claimRefund(SETTLEMENT_ID)).thenReturn(null);
        when(settlementMapper.selectById(SETTLEMENT_ID)).thenReturn(null);

        assertEquals(RefundOutcome.UNKNOWN, service.refundNow(SETTLEMENT_ID));

        verifyNoInteractions(accountMapper, transactionMapper, transactionManager);
    }

    @Test
    void unclaimableAlreadyRefundedRecordReportsRefundedFromFact() {
        when(settlementService.claimRefund(SETTLEMENT_ID)).thenReturn(null);
        when(settlementMapper.selectById(SETTLEMENT_ID))
                .thenReturn(settlement(AiChatSettlementStatus.REFUNDED, 1));

        assertEquals(RefundOutcome.REFUNDED, service.refundNow(SETTLEMENT_ID));

        verifyNoInteractions(accountMapper, transactionMapper, transactionManager);
    }

    @Test
    void failureToReloadOutcomeDoesNotClaimSuccessOrFailure() {
        when(settlementService.claimRefund(SETTLEMENT_ID)).thenReturn(null);
        when(settlementMapper.selectById(SETTLEMENT_ID))
                .thenThrow(new DataAccessResourceFailureException("database unavailable"));

        assertEquals(RefundOutcome.UNKNOWN, service.refundNow(SETTLEMENT_ID));

        verifyNoInteractions(accountMapper, transactionMapper, transactionManager);
    }

    private void givenTransaction() {
        transactionStatus = new SimpleTransactionStatus(true);
        when(transactionManager.getTransaction(any())).thenReturn(transactionStatus);
    }

    private void givenClaimAndSettlement(AiChatSettlementStatus status, int retryCount) {
        when(settlementService.claimRefund(SETTLEMENT_ID)).thenReturn(claim(retryCount));
        AiChatSettlement locked = settlement(status, retryCount);
        when(settlementMapper.selectByIdForUpdate(SETTLEMENT_ID)).thenReturn(locked);
        outcomeStatus = status;
        outcomeRetryCount = retryCount;
        // 退款调用结束后的重读用于判定真实结果；模拟数据库已经提交的状态。
        lenient().when(settlementMapper.selectById(SETTLEMENT_ID))
                .thenAnswer(call -> settlement(outcomeStatus, outcomeRetryCount));
    }

    private static AiChatSettlementService.RefundClaim claim(int retryCount) {
        return new AiChatSettlementService.RefundClaim(SETTLEMENT_ID, USER_ID, REQUEST_ID, 10, retryCount);
    }

    private static AiChatSettlement settlement(AiChatSettlementStatus status, int retryCount) {
        AiChatSettlement settlement = new AiChatSettlement();
        settlement.setId(SETTLEMENT_ID);
        settlement.setUserId(USER_ID);
        settlement.setRequestId(REQUEST_ID);
        settlement.setChargedPoints(10);
        settlement.setStatus(status.name());
        settlement.setRetryCount(retryCount);
        return settlement;
    }

    private static UserPointTransaction validDebit() {
        UserPointTransaction debit = new UserPointTransaction();
        debit.setUserId(USER_ID);
        debit.setType(PointType.AI_CHAT_DEBIT.name());
        debit.setChangeAmount(-10);
        debit.setBusinessKey(DEBIT_KEY);
        debit.setRelatedRecordId(SETTLEMENT_ID);
        debit.setStatus("SUCCESS");
        return debit;
    }

    private static UserPointTransaction validRefund() {
        UserPointTransaction refund = new UserPointTransaction();
        refund.setUserId(USER_ID);
        refund.setType(PointType.AI_CHAT_REFUND.name());
        refund.setChangeAmount(10);
        refund.setBusinessKey(REFUND_KEY);
        refund.setRelatedRecordId(SETTLEMENT_ID);
        refund.setStatus("SUCCESS");
        return refund;
    }

    private static UserPointAccount account(int balance) {
        UserPointAccount account = new UserPointAccount();
        account.setUserId(USER_ID);
        account.setBalance(balance);
        return account;
    }

    @SuppressWarnings("unchecked")
    private static Wrapper<UserPointTransaction> anyQuery() {
        return any(Wrapper.class);
    }
}
