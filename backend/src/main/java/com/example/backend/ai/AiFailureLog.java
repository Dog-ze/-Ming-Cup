package com.example.backend.ai;

import com.example.backend.common.BizException;
import com.example.backend.point.PointService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.TimeUnit;

/** 每个请求单独记录当前阶段，不跨线程共享状态。只输出允许的诊断字段。 */
final class AiFailureLog {
    private static final Logger LOG = LoggerFactory.getLogger(AiFailureLog.class);

    enum Stage {
        VALIDATE, RATE_LIMIT, POINTS, CLASSIFY, CONTEXT, ANSWER, DELIVERY, REFUND,
        BREW_GUIDE, BREW_COMPLETE, BREW_REFUND
    }

    private final String requestId;
    private final long started = System.nanoTime();
    private Stage stage;
    private long stageStarted = started;

    AiFailureLog(String requestId, Stage stage) {
        this.requestId = requestId != null && requestId.matches("[A-Za-z0-9_-]{1,64}") ? requestId : "invalid";
        this.stage = stage;
    }

    void stage(Stage next) {
        stage = next;
        stageStarted = System.nanoTime();
    }

    Stage currentStage() {
        return stage;
    }

    void failed(RuntimeException error) {
        long now = System.nanoTime();
        int code = error instanceof BizException biz ? biz.getCode() : 500;
        String reason = switch (code) {
            case 40902 -> "INSUFFICIENT_POINTS";
            case PointService.CHAT_REQUEST_ALREADY_ACCEPTED -> "DUPLICATE_REQUEST";
            case 42901 -> "RATE_LIMITED";
            default -> error instanceof BizException ? "BUSINESS_ERROR" : "INTERNAL_ERROR";
        };
        String status = "-";
        String type = error.getClass().getSimpleName();
        if (error instanceof DeepSeekException upstream) {
            reason = upstream.reason;
            status = upstream.httpStatus;
            type = upstream.errorType;
        }
        // 异常消息、HTTP 响应体和堆栈可能包含密钥、对话或第三方返回的敏感内容。
        var event = stage == Stage.REFUND || stage == Stage.BREW_REFUND || code == 500
                ? LOG.atError() : LOG.atWarn();
        event.log("AI_FAILURE requestId={} stage={} reason={} code={} httpStatus={} type={} stageMs={} totalMs={}",
                requestId, stage, reason, code, status, type,
                TimeUnit.NANOSECONDS.toMillis(now - stageStarted), TimeUnit.NANOSECONDS.toMillis(now - started));
    }
}
