package com.example.backend.admin.analytics.vo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public final class AdminAnalyticsVO {
    private AdminAnalyticsVO() {
    }

    public record Overview(
            LocalDate startDate, LocalDate endDate,
            String provinceCode, String cityCode,
            Long recommendUsers, Long recommendCount,
            Long favoriteUsers, Long validFavoriteCount, Long cancelFavoriteCount,
            Long convertedUsers, BigDecimal conversionRate,
            boolean conversionInsufficientSample, boolean observationPending,
            int sampleThreshold, long captureFailedRequestsSinceStartup
    ) {
    }

    public record RegionRow(
            String provinceCode, String provinceName,
            String cityCode, String cityName,
            Long recommendUsers, Long recommendCount,
            Long favoriteUsers, Long validFavoriteCount, Long cancelFavoriteCount,
            String topRecommendTeaName, String topFavoriteTeaName,
            boolean recommendInsufficientSample, boolean favoriteInsufficientSample
    ) {
    }

    public record TeaRow(
            Long teaId, String teaName, String category,
            Long recommendUsers, Long recommendCount,
            Long favoriteUsers, Long validFavoriteCount,
            boolean recommendInsufficientSample, boolean favoriteInsufficientSample
    ) {
    }

    public record CategoryRow(
            String category,
            Long recommendUsers, Long recommendCount,
            Long favoriteUsers, Long validFavoriteCount,
            boolean recommendInsufficientSample, boolean favoriteInsufficientSample
    ) {
    }

    public record ConversionRow(
            Long teaId, String teaName, String category,
            long recommendUsers, long convertedUsers, BigDecimal conversionRate
    ) {
    }

    public record Trend(
            LocalDate startDate, LocalDate endDate,
            String provinceCode, String cityCode,
            List<Point> points, boolean observationPending
    ) {
        public Trend {
            points = points == null ? List.of() : List.copyOf(points);
        }

        public record Point(
                LocalDate date,
                Long recommendUsers, Long recommendCount,
                Long favoriteUsers, Long validFavoriteCount, Long cancelFavoriteCount,
                Long convertedUsers, BigDecimal conversionRate,
                boolean conversionInsufficientSample
        ) {
        }
    }
}
