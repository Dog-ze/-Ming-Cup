package com.example.backend.admin.ai.vo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** 成功率单位为百分比，平均耗时单位为毫秒。没有可用样本时对应字段为 null。 */
public record AdminAiOverviewVO(
        LocalDate startDate, LocalDate endDate,
        long totalCount, long finishedCount, long normalCount, long failureCount, long processingCount,
        BigDecimal successRate, BigDecimal averageDurationMs, long retryTotal,
        List<AdminAiTrendVO> trend, List<AdminAiIntentVO> intentDistribution,
        List<AdminAiTeaRankVO> teaRanking, List<AdminAiTeaRankVO> missingTeaRanking
) {
}
