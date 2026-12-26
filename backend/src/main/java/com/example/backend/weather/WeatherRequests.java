package com.example.backend.weather;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 只在工作线程执行外部 HTTP 请求，身份解析、资料读取和缓存仍留在请求线程。 */
@Slf4j
@Component
class WeatherRequests implements AutoCloseable {
    // 上游故障时不堆积任务，满载直接使用历史数据。
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 16, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), task -> new Thread(task, "open-meteo"));

    Lookup start(WeatherProperties properties) {
        return new Lookup(properties);
    }

    final class Lookup {
        private final long deadline;
        private final long attemptLimit;
        private boolean retried;
        private boolean geocodingFailed;

        Lookup(WeatherProperties properties) {
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(properties.getTotalTimeoutSeconds());
            attemptLimit = TimeUnit.SECONDS.toNanos(properties.getReadTimeoutSeconds());
        }

        <T> T geocode(Callable<T> action) {
            // 只有正常返回空结果才继续尝试去掉“市”后缀。
            return geocodingFailed ? null : call("geocode", action);
        }

        <T> T call(String operation, Callable<T> action) {
            for (int attempt = 1; attempt <= 2; attempt++) {
                long start = System.nanoTime();
                if (start >= deadline || Thread.currentThread().isInterrupted()) return null;
                Future<T> task = null;
                try {
                    task = workers.submit(action);
                    return task.get(Math.min(attemptLimit, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                } catch (InterruptedException interrupted) {
                    if (task != null) task.cancel(true);
                    Thread.currentThread().interrupt();
                    return null;
                } catch (ExecutionException | TimeoutException | RejectedExecutionException failure) {
                    if (task != null) task.cancel(true);
                    Throwable cause = failure instanceof ExecutionException ? failure.getCause() : failure;
                    if (cause instanceof Error error) throw error;
                    int status = cause instanceof RestClientResponseException http ? http.getStatusCode().value() : 0;
                    boolean transientFailure = cause instanceof ResourceAccessException
                            || cause instanceof TimeoutException || status == 502 || status == 503 || status == 504;
                    boolean retry = !retried && transientFailure && System.nanoTime() < deadline;
                    // 异常消息可能包含用户坐标，仅记录类型、状态和耗时。
                    log.warn("Open-Meteo operation={} attempt={} elapsedMs={} cause={} status={} retry={}",
                            operation, attempt, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
                            cause.getClass().getSimpleName(), status, retry);
                    if (!retry) {
                        if ("geocode".equals(operation)) geocodingFailed = true;
                        return null;
                    }
                    retried = true;
                }
            }
            return null;
        }
    }

    @Override
    public void close() {
        workers.shutdownNow();
    }
}
