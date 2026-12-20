package com.example.backend.ai;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(6)
class AiChatRetryTest {
    private final AiProperties config = new AiProperties();
    private final AiChatRetry retry = new AiChatRetry(config);
    private final AtomicInteger calls = new AtomicInteger();

    @BeforeEach
    void noDelay() {
        config.setChatRetryDelayMillis(0);
    }

    @AfterEach
    void stopWorkers() {
        retry.shutdown();
    }

    private AiChatRetry.Session session() {
        return retry.begin("test-chat", System.nanoTime());
    }

    @Test
    void truncatedSelectionDiscardsFailedAttempt() {
        var parser = session().select(send -> {
            if (calls.incrementAndGet() == 1) {
                send.accept("discard");
                throw DeepSeekException.incomplete("length");
            }
            send.accept("second");
        });
        assertThat(parser.body()).isEqualTo("second");
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void filteredSelectionDoesNotRetry() {
        assertThatThrownBy(() -> session().select(send -> {
            calls.incrementAndGet();
            throw DeepSeekException.incomplete("content_filter");
        })).isInstanceOf(DeepSeekException.class);
        assertThat(calls.get()).isOne();
    }

    @Test
    void visibleAnswerDoesNotReplayOnLength() {
        var output = new ArrayList<String>();
        assertThatThrownBy(() -> session().answer(send -> {
            send.accept("partial");
            throw DeepSeekException.incomplete("length");
        }, output::add)).isInstanceOf(DeepSeekException.class);
        assertThat(output).containsExactly("partial");
    }

    @ParameterizedTest
    @ValueSource(ints = {502, 503, 504})
    void transientProviderErrorBeforeFirstChunkRetriesOnce(int status) {
        var replies = new ArrayList<String>();
        session().answer(publish -> {
            if (calls.incrementAndGet() == 1) throw DeepSeekException.http(status);
            publish.accept("龙井");
            publish.accept("85℃");
        }, replies::add);
        assertThat(replies).containsExactly("龙井", "85℃");
        assertThat(calls.get()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 429, 500})
    void otherHttpErrorsAreNotRetried(int status) {
        assertSingleAttempt(DeepSeekException.http(status));
    }

    @ParameterizedTest
    @ValueSource(strings = {"READ_TIMEOUT", "STREAM_INTERRUPTED", "MISSING_CONFIG", "LOCAL_BUSY", "IO_ERROR"})
    void nonRetryableFailures(String reason) {
        assertSingleAttempt(new DeepSeekException(reason, "private"));
    }

    @Test
    void retryCanBeDisabled() {
        config.setChatMaxRetries(0);
        assertSingleAttempt(DeepSeekException.http(502));
    }

    @Test
    void insufficientTimePreventsRetry() {
        config.setChatTotalTimeoutSeconds(1);
        assertSingleAttempt(DeepSeekException.http(503));
    }

    private void assertSingleAttempt(DeepSeekException failure) {
        assertThatThrownBy(() -> session().classify(() -> {
            calls.incrementAndGet();
            throw failure;
        })).isSameAs(failure);
        assertThat(calls.get()).isOne();
    }

    @Test
    void retryLimitIsCappedAndDoesNotLeakToNextQuestion() {
        config.setChatMaxRetries(20);
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> session().classify(() -> {
                calls.incrementAndGet();
                throw DeepSeekException.http(503);
            })).isInstanceOf(DeepSeekException.class);
        }
        assertThat(calls.get()).isEqualTo(4);
    }

    @Test
    void emptyClassificationRetriesOnceWithinTheSameRequest() {
        var attempt = session();
        String result = attempt.classify(() -> {
            if (calls.incrementAndGet() == 1) throw new DeepSeekException("EMPTY_RESPONSE", "empty");
            return "ok";
        });
        assertThat(result).isEqualTo("ok");
        assertThat(attempt.retryCount()).isOne();
        assertThat(calls.get()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"INVALID_CLASSIFICATION", "EMPTY_RESPONSE"})
    void classificationFailuresAreNotRetryableForAnswers(String reason) {
        assertThatThrownBy(() -> session().answer(publish -> {
            calls.incrementAndGet();
            throw new DeepSeekException(reason, "分类异常");
        }, ignored -> {})).isInstanceOf(DeepSeekException.class);
        assertThat(calls.get()).isOne();
    }

    @Test
    void partialAnswerCannotRestartEvenIfTheErrorWouldNormallyBeRetryable() {
        var replies = new ArrayList<String>();
        assertThatThrownBy(() -> session().answer(publish -> {
            calls.incrementAndGet();
            publish.accept("第一段");
            throw DeepSeekException.http(503);
        }, replies::add)).isInstanceOf(DeepSeekException.class);
        assertThat(replies).containsExactly("第一段");
        assertThat(calls.get()).isOne();
    }

    @Test
    void fullChunkBufferPreservesOrderAndCompletionOnCallerThread() {
        var caller = Thread.currentThread();
        var replies = new ArrayList<String>();
        List<String> expected = IntStream.range(0, 500).mapToObj(String::valueOf).toList();
        session().answer(publish -> expected.forEach(publish), chunk -> {
            assertThat(Thread.currentThread()).isSameAs(caller);
            replies.add(chunk);
        });
        assertThat(replies).isEqualTo(expected);
    }

    @Test
    void stopsWaitingAndRejectsLateOutputEvenIfInterruptIsSwallowed() throws Exception {
        config.setChatTotalTimeoutSeconds(1);
        var finished = new CountDownLatch(1);
        var replies = new ArrayList<String>();
        assertThatThrownBy(() -> session().answer(publish -> {
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException ignored) {
                // 模拟已经收到取消信号却仍然返回内容的网络调用。
                try {
                    publish.accept("迟到的回答");
                } finally {
                    finished.countDown();
                }
            }
        }, replies::add)).isInstanceOfSatisfying(DeepSeekException.class,
                error -> assertThat(error.reason).isEqualTo("READ_TIMEOUT"));
        assertThat(finished.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(replies).isEmpty();
    }

    @Test
    void waitingForClassificationIsBoundedByTheSameDeadline() {
        config.setChatTotalTimeoutSeconds(1);
        assertThatThrownBy(() -> session().classify(() -> {
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "late";
        })).isInstanceOfSatisfying(DeepSeekException.class,
                error -> assertThat(error.reason).isEqualTo("READ_TIMEOUT"));
    }

    @Test
    void saturationRejectsExcessCallsWithoutDroppingAcceptedRequests() throws Exception {
        // 独立池最多执行 8 个调用，另有 8 个等候位置。
        var callers = Executors.newFixedThreadPool(17);
        var results = new ExecutorCompletionService<String>(callers);
        var release = new CountDownLatch(1);
        try {
            for (int i = 0; i < 17; i++) {
                results.submit(() -> {
                    try {
                        return session().classify(() -> {
                            calls.incrementAndGet();
                            try {
                                release.await();
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException(e);
                            }
                            return "ok";
                        });
                    } catch (DeepSeekException error) {
                        return error.reason;
                    }
                });
            }
            assertThat(results.take().get()).isEqualTo("LOCAL_BUSY");
            release.countDown();
            for (int i = 0; i < 16; i++) assertThat(results.take().get()).isEqualTo("ok");
            assertThat(calls.get()).isEqualTo(16);
        } finally {
            release.countDown();
            callers.shutdownNow();
        }
    }

    @Test
    void unavailableExecutorReturnsBusyWithoutCallingModel() {
        retry.shutdown();
        assertThatThrownBy(() -> session().classify(calls::incrementAndGet))
                .isInstanceOfSatisfying(DeepSeekException.class,
                        error -> assertThat(AiChatError.from(error)).isEqualTo(AiChatError.AI_BUSY));
        assertThat(calls.get()).isZero();
    }

    @Test
    void delayedRetryLogsSafeFieldsOnly() {
        var logger = (Logger) LoggerFactory.getLogger(AiChatRetry.class);
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try {
            config.setChatRetryDelayMillis(50);
            long start = System.nanoTime();
            var value = retry.begin("private\nheader", start).classify(() -> {
                if (calls.incrementAndGet() == 1) throw new DeepSeekException("CONNECT_TIMEOUT", "private-key");
                return "private-result";
            });
            assertThat(value).isEqualTo("private-result");
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isGreaterThanOrEqualTo(45);
            assertThat(events.list).hasSize(2);
            assertThat(events.list.get(0).getFormattedMessage())
                    .contains("AI_RETRY requestId=invalid stage=CLASSIFY reason=CONNECT_TIMEOUT", "delayMs=50");
            assertThat(events.list.get(1).getFormattedMessage()).contains("AI_RETRY_SUCCESS", "attempt=2");
            for (var entry : events.list) {
                assertThat(entry.getFormattedMessage()).contains("elapsedMs=").doesNotContain("private", "\n");
                assertThat(entry.getThrowableProxy()).isNull();
            }
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }
}
