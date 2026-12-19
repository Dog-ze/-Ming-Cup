package com.example.backend.admin.ai;

import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

public record AdminAiOverviewQuery(
        Integer days,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate
) {
}
