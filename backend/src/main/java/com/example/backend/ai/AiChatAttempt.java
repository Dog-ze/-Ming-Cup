package com.example.backend.ai;

import com.example.backend.ai.AiFailureLog.Stage;
import com.example.backend.ai.settlement.AiChatSettlementService;
import com.example.backend.ai.vo.AiChatResult;
import com.example.backend.enums.AiQuestionStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;

/** 一次流式回答的收尾器。执行令牌保证旧连接的收尾不会推进已被重试接管的状态。 */
final class AiChatAttempt implements AiChatDelivery {
    private static final Logger LOG = LoggerFactory.getLogger(AiChatAttempt.class);
    static final String REASON_DONE_FAILED = "回答已开始发送，但 done 事件或最终交付结果未确认";
    static final String REASON_SUCCESS_NOT_ACCEPTED = "回答已发送完毕，但结算状态未能确认为成功";
    static final String REASON_DONE_NOT_RECORDED = "回答已发送完毕，但交付完成记录未能写入";

    private final long settlementId;
    private final String token;
    private final AiChatSettlementService settlementService;
    private final AiQuestionLogService questionLogs;
    private final AiQuestionLogService.Ticket ticket;
    private final TeaQuestionClassifier.Result classification;
    private final AiQuestionStatus answerStatus;
    private final int retryCount;
    private final AiChatResult result;
    private final AiFailureLog trace;
    private final AtomicBoolean finalized = new AtomicBoolean(false);

    AiChatAttempt(AiChatSettlementService.Lease lease, AiChatSettlementService settlementService,
                  AiQuestionLogService questionLogs, AiQuestionLogService.Ticket ticket,
                  TeaQuestionClassifier.Result classification, AiQuestionStatus answerStatus, int retryCount,
                  AiChatResult result, AiFailureLog trace) {
        this.settlementId = lease.settlementId();
        this.token = lease.token();
        this.settlementService = settlementService;
        this.questionLogs = questionLogs;
        this.ticket = ticket;
        this.classification = classification;
        this.answerStatus = answerStatus;
        this.retryCount = retryCount;
        this.result = result;
        this.trace = trace;
    }

    @Override
    public AiChatResult result() {
        return result;
    }

    /**
     * 由控制器在 done 帧已经成功写出后调用。状态更新失败时保持未退款，
     * 记录会停在 PROCESSING/REVIEW_REQUIRED，由清理工或人工核对接管。
     */
    @Override
    public void complete() {
        if (!finalized.compareAndSet(false, true)) return;
        boolean accepted;
        try {
            accepted = settlementService.markSuccess(settlementId, token);
        } catch (RuntimeException failure) {
            trace.stage(Stage.DELIVERY);
            trace.failed(failure);
            LOG.warn("AI_CHAT_SUCCESS_RECORD_FAILED settlementId={} type={}",
                    settlementId, failure.getClass().getSimpleName());
            questionLogs.failed(ticket, classification, AiQuestionStatus.FAILED, retryCount,
                    Stage.DELIVERY, new IllegalStateException("问茶成功状态写入失败"));
            return;
        }
        if (!accepted) {
            try {
                settlementService.markDeliveryUncertain(settlementId, token, REASON_SUCCESS_NOT_ACCEPTED);
            } catch (RuntimeException failure) {
                LOG.warn("AI_CHAT_UNCERTAIN_RECORD_FAILED settlementId={} type={}",
                        settlementId, failure.getClass().getSimpleName());
            }
            trace.stage(Stage.DELIVERY);
            trace.failed(new IllegalStateException(REASON_SUCCESS_NOT_ACCEPTED));
            questionLogs.failed(ticket, classification, AiQuestionStatus.FAILED, retryCount,
                    Stage.DELIVERY, new IllegalStateException(REASON_SUCCESS_NOT_ACCEPTED));
            return;
        }
        questionLogs.finish(ticket, classification, answerStatus, retryCount);
    }

    /**
     * SSE 控制器写出 done 帧后调用。这里只记录“服务端已写完”，最终 SUCCESS 由客户端回执推进；
     * 回执未到达时记录停在 PROCESSING，超过时限由清理工转人工核对，不自动退款。
     */
    @Override
    public void finishDelivery() {
        if (!finalized.compareAndSet(false, true)) return;
        boolean accepted;
        try {
            accepted = settlementService.markDeliveryDone(settlementId, token);
        } catch (RuntimeException failure) {
            trace.stage(Stage.DELIVERY);
            trace.failed(failure);
            LOG.warn("AI_CHAT_DELIVERY_DONE_RECORD_FAILED settlementId={} type={}",
                    settlementId, failure.getClass().getSimpleName());
            questionLogs.failed(ticket, classification, AiQuestionStatus.FAILED, retryCount,
                    Stage.DELIVERY, new IllegalStateException("问茶交付完成记录写入失败"));
            return;
        }
        if (!accepted) {
            try {
                settlementService.markDeliveryUncertain(settlementId, token, REASON_DONE_NOT_RECORDED);
            } catch (RuntimeException failure) {
                LOG.warn("AI_CHAT_UNCERTAIN_RECORD_FAILED settlementId={} type={}",
                        settlementId, failure.getClass().getSimpleName());
            }
            trace.stage(Stage.DELIVERY);
            trace.failed(new IllegalStateException(REASON_DONE_NOT_RECORDED));
            questionLogs.failed(ticket, classification, AiQuestionStatus.FAILED, retryCount,
                    Stage.DELIVERY, new IllegalStateException(REASON_DONE_NOT_RECORDED));
            return;
        }
        questionLogs.finish(ticket, classification, answerStatus, retryCount);
    }

    @Override
    public void markDeliveryUncertain(RuntimeException failure) {
        if (!finalized.compareAndSet(false, true)) return;
        trace.stage(Stage.DELIVERY);
        trace.failed(failure);
        try {
            settlementService.markDeliveryUncertain(settlementId, token, REASON_DONE_FAILED);
        } catch (RuntimeException recordFailure) {
            LOG.warn("AI_CHAT_UNCERTAIN_RECORD_FAILED settlementId={} type={}",
                    settlementId, recordFailure.getClass().getSimpleName());
        }
        questionLogs.failed(ticket, classification, AiQuestionStatus.FAILED, retryCount,
                Stage.DELIVERY, failure);
    }
}
