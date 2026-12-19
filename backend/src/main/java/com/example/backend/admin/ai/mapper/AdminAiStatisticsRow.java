package com.example.backend.admin.ai.mapper;

import java.math.BigDecimal;

public record AdminAiStatisticsRow(long totalCount, long normalCount, long failureCount,
                                   long processingCount, BigDecimal averageDurationMs, long retryTotal) {
}
