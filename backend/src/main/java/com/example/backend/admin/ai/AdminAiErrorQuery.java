package com.example.backend.admin.ai;

import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

public record AdminAiErrorQuery(
        Long page, Long pageSize, Long userId, String requestId,
        String errorType, String errorStage, String errorCode,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
        Boolean failedOnly
) {
    public AdminAiErrorQuery(Long page, Long pageSize, Long userId, String requestId, String errorType,
                             String errorStage, String errorCode, LocalDate startDate, LocalDate endDate) {
        this(page, pageSize, userId, requestId, errorType, errorStage, errorCode, startDate, endDate, null);
    }
}
