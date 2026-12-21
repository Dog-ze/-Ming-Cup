package com.example.backend.ai;

import com.example.backend.ai.AiFailureLog.Stage;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** 同一轮问茶的分类与回答共享一次重试机会和同一个截止时间。 */
@Component
public class AiChatRetry {
    private static final Logger LOG = LoggerFactory.getLogger(AiChatRetry.class);
    private static final int WORKERS = 8;
    private final AiProperties properties;
    private final ThreadPoolExecutor executor;

    public AiChatRetry(AiProperties properties) {
        this.properties = properties;
        // 不能让等待结果的 SSE 线程和执行模型请求的线程互相占满同一个池。
        // 小队列允许分类刚结束、工作线程尚未空闲时提交回答任务。
        var threads = new CustomizableThreadFactory("ai-call-");
        threads.setDaemon(true);
        executor = new ThreadPoolExecutor(WORKERS, WORKERS, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(WORKERS), threads);
        executor.allowCoreThreadTimeOut(true);
    }

    @PreDestroy
    public void shutdown() {
        for (Runnable queued : executor.shutdownNow()) {
            if (queued instanceof FutureTask<?> task) task.cancel(false);
        }
    }

    Session begin(String requestId, long startedNanos) {
        return new Session(requestId, startedNanos);
    }

    private static boolean retryable(DeepSeekException failure, Stage stage) {
        return switch (failure.reason) {
            case "CONNECT_TIMEOUT" -> true;
            case "INVALID_CLASSIFICATION", "EMPTY_RESPONSE" -> stage == Stage.CLASSIFY;
            case "UPSTREAM_HTTP" -> switch (failure.httpStatus) {
                case "502", "503", "504" -> true;
                default -> false;
            };
            default -> false;
        };
    }

    private static DeepSeekException timeout() {
        return new DeepSeekException("READ_TIMEOUT", "AI 回答等待超时，请重新提问。");
    }

    private static DeepSeekException interrupted() {
        Thread.currentThread().interrupt();
        return new DeepSeekException("STREAM_INTERRUPTED", "AI 回答中断，请稍后重试。");
    }

    record RetryInfo(Stage stage, String reason, long elapsedMs, int delayMs) {}

    final class Session {
        private Consumer<RetryInfo> retryListener = ignored -> {};

        void onRetry(Consumer<RetryInfo> listener) {
            retryListener = listener;
        }
        private final String requestId;
        private final long deadline;
        private final int delayMs;
        private boolean retryAvailable;
        private boolean outputStarted;
        private final AtomicInteger retryCount = new AtomicInteger();

        int retryCount() {
            return retryCount.get();
        }

        private Session(String requestId, long start) {
            this.requestId = requestId != null && requestId.matches("[A-Za-z0-9_-]{1,64}") ? requestId : "invalid";
            retryAvailable = properties.getChatMaxRetries() > 0;
            delayMs = Math.max(0, Math.min(3000, properties.getChatRetryDelayMillis()));
            int seconds = Math.max(1, Math.min(50, properties.getChatTotalTimeoutSeconds()));
            deadline = start + TimeUnit.SECONDS.toNanos(seconds);
        }

        void checkDeadline() {
            if (Thread.currentThread().isInterrupted()) throw interrupted();
            if (deadline - System.nanoTime() <= 0) throw timeout();
        }

        <T> T classify(Supplier<T> call) {
            return execute(Stage.CLASSIFY, ignored -> call.get(), ignored -> {});
        }

        void answer(Consumer<Consumer<String>> call, Consumer<String> onDelta) {
            execute(Stage.ANSWER, publish -> {
                call.accept(publish);
                return null;
            }, onDelta);
        }

        // No SSE output during selection. Discard the entire parser on a failed attempt.
        AiRecommendStreamParser select(Consumer<Consumer<String>> call) {
            return execute(Stage.ANSWER, ignored -> {
                var parser = new AiRecommendStreamParser();
                call.accept(chunk -> parser.accept(chunk, text -> {}));
                return parser;
            }, ignored -> {}, true);
        }

        private <T> T execute(Stage stage, Function<Consumer<String>, T> call, Consumer<String> onDelta) {
            return execute(stage, call, onDelta, false);
        }

        private <T> T execute(Stage stage, Function<Consumer<String>, T> call, Consumer<String> onDelta,
                              boolean selection) {
            RetryInfo previousFailure = null;
            for (int attempt = 1; ; attempt++) {
                checkDeadline();
                long start = System.nanoTime();
                try {
                    T result = executeOnce(call, onDelta, previousFailure);
                    if (attempt > 1) {
                        LOG.info("AI_RETRY_SUCCESS requestId={} stage={} attempt={} elapsedMs={}",
                                requestId, stage, attempt, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
                    }
                    return result;
                } catch (DeepSeekException failure) {
                    long now = System.nanoTime();
                    long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - now);
                    boolean truncated = (selection || stage == Stage.CLASSIFY) && "INCOMPLETE_ANSWER".equals(failure.reason)
                            && "length".equals(failure.finishReason);
                    if (!retryAvailable || outputStarted || !(truncated || retryable(failure, stage))
                            || remainingMs <= delayMs + 1000L || Thread.currentThread().isInterrupted()) {
                        throw failure;
                    }
                    retryAvailable = false;
                    String reason = truncated ? "OUTPUT_TOKEN_LIMIT" : AiQuestionLogService.errorCode(failure);
                    previousFailure = new RetryInfo(stage, reason, TimeUnit.NANOSECONDS.toMillis(now - start), delayMs);
                    LOG.warn("AI_RETRY requestId={} stage={} reason={} type={} httpStatus={} attempt={} nextAttempt={} " +
                                    "delayMs={} elapsedMs={} remainingMs={}", requestId, stage, failure.reason,
                            failure.errorType, failure.httpStatus, attempt, attempt + 1, delayMs,
                            TimeUnit.NANOSECONDS.toMillis(now - start), remainingMs);
                    try {
                        Thread.sleep(delayMs);
                    } catch (InterruptedException e) {
                        throw interrupted();
                    }
                }
            }
        }

        /** 只有调用方能发送 SSE。每次尝试独立缓冲，取消后迟到的内容不会写入当前回答。 */
        private <T> T executeOnce(Function<Consumer<String>, T> call, Consumer<String> onDelta, RetryInfo previousFailure) {
            BlockingQueue<String> chunks = new ArrayBlockingQueue<>(32);
            FutureTask<T> task = new FutureTask<>(() -> {
                checkDeadline();
                // 被拒绝、排队时取消或等待期间超时的重试不计入实际调用次数。
                if (previousFailure != null) {
                    retryCount.incrementAndGet();
                    retryListener.accept(previousFailure);
                }
                return call.apply(content -> publish(chunks, content));
            }) {
                @Override protected void done() {
                    // 唤醒正在等待首字或下一片段的线程。队列满时，消费完后用 isDone 判断结束。
                    chunks.offer("");
                }
            };
            try {
                executor.execute(task);
            } catch (RejectedExecutionException e) {
                throw new DeepSeekException("LOCAL_BUSY", "当前 AI 服务繁忙，请稍后再试。");
            }

            try {
                while (!task.isDone() || !chunks.isEmpty()) {
                    checkDeadline();
                    String chunk = chunks.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                    if (chunk == null) throw timeout();
                    if (chunk.isEmpty()) break;
                    checkDeadline();
                    outputStarted = true;
                    onDelta.accept(chunk);
                }
                checkDeadline();
                return task.get();
            } catch (InterruptedException e) {
                throw interrupted();
            } catch (CancellationException e) {
                throw new DeepSeekException("STREAM_INTERRUPTED", "AI 回答中断，请稍后重试。");
            } catch (ExecutionException e) {
                if (e.getCause() instanceof RuntimeException failure) throw failure;
                if (e.getCause() instanceof Error error) throw error;
                throw new DeepSeekException("CLIENT_ERROR", "AI 服务暂时不可用，请稍后重试。");
            } finally {
                if (task.cancel(true)) executor.remove(task);
            }
        }

        private void publish(BlockingQueue<String> chunks, String content) {
            if (content == null || content.isEmpty()) return;
            checkDeadline();
            try {
                if (!chunks.offer(content, deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) throw timeout();
            } catch (InterruptedException e) {
                throw interrupted();
            }
        }
    }
}
