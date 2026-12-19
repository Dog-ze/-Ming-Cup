package com.example.backend.admin.ai.vo;

import java.time.LocalDate;
public record AdminAiTrendVO(LocalDate date, long totalCount, long failureCount) {
}
