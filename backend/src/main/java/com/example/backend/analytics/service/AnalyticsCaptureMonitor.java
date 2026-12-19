package com.example.backend.analytics.service;

import org.springframework.stereotype.Component;
import java.util.concurrent.atomic.AtomicLong;

/** 与统计数据库解耦，数据库不可用时也能记录故障量。进程重启后重新计数。 */
@Component
public class AnalyticsCaptureMonitor {
    private final AtomicLong failedRequests = new AtomicLong();

    public void recordFailure() {
        failedRequests.incrementAndGet();
    }

    public long failedRequestsSinceStartup() {
        return failedRequests.get();
    }
}
