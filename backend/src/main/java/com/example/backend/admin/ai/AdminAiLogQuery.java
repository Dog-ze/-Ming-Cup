package com.example.backend.admin.ai;

import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

/** 管理员列表筛选条件，日期按上海本地日解释。 */
public record AdminAiLogQuery(
        Long page, Long pageSize, Long userId, String requestId, String teaName,
        String scope, String intent, String status,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
        String statusGroup, Boolean exactTeaName, Boolean hasDuration
) {
    public AdminAiLogQuery(Long page, Long pageSize, Long userId, String requestId, String teaName,
                           String scope, String intent, String status, LocalDate startDate, LocalDate endDate) {
        this(page, pageSize, userId, requestId, teaName, scope, intent, status, startDate, endDate, null, null, null);
    }
}
