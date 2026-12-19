package com.example.backend.admin.analytics.dto;

import java.time.LocalDate;

public record AnalyticsQuery(
        LocalDate startDate,
        LocalDate endDate,
        String provinceCode,
        String cityCode,
        String level,
        Long page,
        Long pageSize,
        String sortBy,
        String sortOrder
) {
}
