package com.example.backend.admin.ai.vo;

public record AdminAiErrorSummaryVO(long totalCount, long failedCount, long refundFailedCount,
                                    long timeoutPendingCount) {
}
