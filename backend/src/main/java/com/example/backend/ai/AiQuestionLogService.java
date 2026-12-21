package com.example.backend.ai;

import com.example.backend.common.BizException;
import com.example.backend.entity.AiQuestionLog;
import com.example.backend.enums.AiQuestionStatus;
import com.example.backend.mapper.AiQuestionLogMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 每次问茶最多创建一行。按提交顺序独立写库，不让日志故障触发问茶退款。 */
@Service
@RequiredArgsConstructor
public class AiQuestionLogService {
    private static final Logger LOG = LoggerFactory.getLogger(AiQuestionLogService.class);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> SAFE_REASONS = Set.of(
            "CONNECT_TIMEOUT", "READ_TIMEOUT", "DNS_ERROR", "TLS_ERROR", "CONNECT_ERROR",
            "INVALID_RESPONSE", "INVALID_CLASSIFICATION", "EMPTY_RESPONSE", "STREAM_INTERRUPTED",
            "STREAM_ERROR", "INCOMPLETE_ANSWER", "MISSING_CONFIG", "LOCAL_BUSY", "IO_ERROR",
            "CLIENT_ERROR", "UPSTREAM_HTTP", "INVALID_RECOMMENDATION");

    private final AiQuestionLogMapper mapper;
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(1000), task -> {
                Thread thread = new Thread(task, "ai-question-log-writer");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());

    static final class Ticket {
        private final String requestId;
        private final long startedNanos;
        // 只有单线程写入队列访问主键。插入失败时不根据请求号查找或覆盖旧记录。
        private Long id;

        Ticket(String requestId, long startedNanos) {
            this.requestId = requestId != null && requestId.matches("[A-Za-z0-9_-]{1,64}") ? requestId : "invalid";
            this.startedNanos = startedNanos;
        }
    }

    Ticket start(Long userId, String requestId, long startedNanos) {
        Ticket ticket = new Ticket(requestId, startedNanos);
        submit(ticket, "CREATE", () -> {
            LocalDateTime now = LocalDateTime.now(ZONE);
            AiQuestionLog row = new AiQuestionLog();
            row.setUserId(userId);
            row.setRequestId(requestId);
            row.setStatus(AiQuestionStatus.PROCESSING.name());
            row.setRetryCount(0);
            row.setCreatedAt(now.minusNanos(Math.max(0, System.nanoTime() - startedNanos)));
            row.setUpdatedAt(row.getCreatedAt());
            if (mapper.createLog(row) != 1 || row.getId() == null) {
                throw new IllegalStateException("Missing generated question log ID");
            }
            ticket.id = row.getId();
        });
        return ticket;
    }

    void classified(Ticket ticket, TeaQuestionClassifier.Result result, int retries) {
        save(ticket, result, AiQuestionStatus.PROCESSING, retries, null, null);
    }

    void finish(Ticket ticket, TeaQuestionClassifier.Result result, AiQuestionStatus status, int retries) {
        save(ticket, result, status, retries, null, null);
    }

    void failed(Ticket ticket, TeaQuestionClassifier.Result result, AiQuestionStatus status, int retries,
                AiFailureLog.Stage stage, RuntimeException error) {
        save(ticket, result, status, retries, stage, error);
    }

    private void save(Ticket ticket, TeaQuestionClassifier.Result result, AiQuestionStatus status, int retries,
                      AiFailureLog.Stage stage, RuntimeException error) {
        boolean processing = status == AiQuestionStatus.PROCESSING;
        String action = processing ? "CLASSIFIED" : "FINISH";
        // 在问答线程制作快照。队列不持有原始问题、历史消息或异常对象，耗时不含排队写库时间。
        try {
            AiQuestionLog row = new AiQuestionLog();
            if (result != null) {
                row.setScope(result.scope().name());
                if (result.intent() != null) row.setIntent(result.intent().name());
                String tea = result.teaName();
                if (tea != null && !tea.isBlank() && tea.codePointCount(0, tea.length()) <= 100) {
                    row.setTeaName(tea.strip());
                }
            }
            row.setStatus(status.name());
            row.setRetryCount(retries);
            if (!processing) {
                row.setDurationMs(TimeUnit.NANOSECONDS.toMillis(Math.max(0, System.nanoTime() - ticket.startedNanos)));
            }
            if (stage != null) row.setErrorStage(stage.name());
            if (error != null) row.setErrorCode(errorCode(error));
            row.setUpdatedAt(LocalDateTime.now(ZONE));
            submit(ticket, action, () -> {
                if (ticket.id == null) return;
                row.setId(ticket.id);
                if (mapper.updateProgress(row) != 1) {
                    LOG.warn("AI_QUESTION_LOG_UPDATE_SKIPPED requestId={} action={}", ticket.requestId, action);
                }
            });
        } catch (RuntimeException failure) {
            warn(ticket, action, failure);
        }
    }

    void retried(Ticket ticket, AiChatRetry.RetryInfo info) {
        submit(ticket, "RETRY", () -> {
            if (ticket.id == null) return;
            if (mapper.recordRetry(ticket.id, info.stage().name(), info.reason(), info.elapsedMs(), info.delayMs()) != 1) {
                LOG.warn("AI_QUESTION_LOG_UPDATE_SKIPPED requestId={} action=RETRY", ticket.requestId);
            }
        });
    }

    static String errorCode(RuntimeException error) {
        if (error instanceof DeepSeekException upstream) {
            if ("UPSTREAM_HTTP".equals(upstream.reason) && upstream.httpStatus.matches("[0-9]{3}")) {
                return "UPSTREAM_HTTP_" + upstream.httpStatus;
            }
            return upstream.reason != null && SAFE_REASONS.contains(upstream.reason) ? upstream.reason : "AI_ERROR";
        }
        return error instanceof BizException biz ? "BIZ_" + biz.getCode() : "INTERNAL_ERROR";
    }

    private void submit(Ticket ticket, String action, Runnable task) {
        try {
            writer.execute(() -> {
                try {
                    task.run();
                } catch (RuntimeException failure) {
                    warn(ticket, action, failure);
                }
            });
        } catch (RuntimeException rejected) {
            warn(ticket, action, rejected);
        }
    }

    private static void warn(Ticket ticket, String action, RuntimeException failure) {
        LOG.warn("AI_QUESTION_LOG_WRITE_FAILED requestId={} action={} type={}",
                ticket.requestId, action, failure.getClass().getSimpleName());
    }

    @PreDestroy
    public void shutdown() {
        writer.shutdown();
        try {
            if (!writer.awaitTermination(5, TimeUnit.SECONDS)) {
                LOG.warn("AI_QUESTION_LOG_SHUTDOWN dropped={}", writer.shutdownNow().size());
            }
        } catch (InterruptedException interrupted) {
            writer.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
