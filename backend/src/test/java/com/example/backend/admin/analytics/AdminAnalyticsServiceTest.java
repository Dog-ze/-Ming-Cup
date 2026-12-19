package com.example.backend.admin.analytics;

import com.example.backend.admin.analytics.dto.AnalyticsQuery;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.ConversionRow;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.FavSummary;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.FavTrendRow;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.RecSummary;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.RecTrendRow;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.RegionRow;
import com.example.backend.admin.analytics.mapper.AdminAnalyticsMapper.TeaRow;
import com.example.backend.analytics.region.RegionResolver;
import com.example.backend.common.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminAnalyticsServiceTest {
    @Mock
    private AdminAnalyticsMapper mapper;

    @Mock
    private RegionResolver regionResolver;

    private AdminAnalyticsService service;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(
                Instant.parse("2026-12-16T14:00:00Z"),
                ZoneId.of("Asia/Shanghai")
        );
        service = new AdminAnalyticsService(mapper, regionResolver, clock, new com.example.backend.analytics.service.AnalyticsCaptureMonitor());
    }

    @Test
    void overviewCalculatesConversionRate() {
        when(mapper.selectRecSummary(any())).thenReturn(new RecSummary(10, 12, 5));
        when(mapper.selectFavSummary(any())).thenReturn(new FavSummary(8, 9, 1, 1));

        var result = service.overview(query("2026-12-10", "2026-12-16", null, null));

        assertEquals(10L, result.recommendUsers());
        assertEquals(12L, result.recommendCount());
        assertEquals(8L, result.favoriteUsers());
        assertEquals(9L, result.validFavoriteCount());
        assertEquals(1L, result.cancelFavoriteCount());
        assertEquals(5L, result.convertedUsers().longValue());
        assertEquals(new BigDecimal("50.00"), result.conversionRate());
        assertFalse(result.conversionInsufficientSample());
        assertTrue(result.observationPending());
    }

    @Test
    void overviewShowsConversionForSingleUser() {
        when(mapper.selectRecSummary(any())).thenReturn(new RecSummary(1, 1, 1));
        when(mapper.selectFavSummary(any())).thenReturn(new FavSummary(1, 1, 0, 0));

        var result = service.overview(query("2026-12-10", "2026-12-16", null, null));

        assertEquals(1L, result.convertedUsers().longValue());
        assertEquals(new BigDecimal("100.00"), result.conversionRate());
        assertFalse(result.conversionInsufficientSample());
        assertEquals(1, result.sampleThreshold());
    }

    @Test
    void productionThresholdHidesSmallCountsAndMinorityConversion() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "minSampleUsers", 5);
        when(mapper.selectRecSummary(any())).thenReturn(new RecSummary(6, 10, 1));
        when(mapper.selectFavSummary(any())).thenReturn(new FavSummary(1, 8, 6, 1));
        var result = service.overview(query("2026-12-10", "2026-12-16", null, null));
        assertEquals(6L, result.recommendUsers());
        assertNull(result.convertedUsers());
        assertNull(result.conversionRate());
        assertNull(result.favoriteUsers());
        assertNull(result.validFavoriteCount());
        assertNull(result.cancelFavoriteCount());
        assertEquals(5,result.sampleThreshold());
    }

    @Test
    void productionThresholdSuppressesComplementaryRankingValues() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "minSampleUsers", 5);
        when(mapper.selectTeaRows(any())).thenReturn(List.of(
                new TeaRow(1L,"A","绿茶",6,6,0,0),
                new TeaRow(2L,"B","红茶",1,1,0,0)));
        assertTrue(service.teaRanking(query("2026-12-10","2026-12-16",null,null)).list().isEmpty());
    }

    @Test
    void overviewShowsZeroConversionWithoutRecommendations() {
        when(mapper.selectRecSummary(any())).thenReturn(new RecSummary(0, 0, 0));
        when(mapper.selectFavSummary(any())).thenReturn(new FavSummary(0, 0, 0, 0));

        var result = service.overview(query("2026-12-10", "2026-12-16", null, null));

        assertEquals(0L, result.convertedUsers().longValue());
        assertNull(result.conversionRate());
        assertFalse(result.conversionInsufficientSample());
        assertEquals(0L, result.recommendUsers());
        assertEquals(0L, result.validFavoriteCount());
    }

    @Test
    void regionRowShowsZeroFavoriteCountWithoutSampleWarning() {
        when(regionResolver.isKnownProvinceCode("320000")).thenReturn(true);
        when(regionResolver.provinceCodeOfCity("320500")).thenReturn("320000");
        when(mapper.selectCityRegionRows(any())).thenReturn(List.of(
                new RegionRow("320000", "江苏省", "320500", "苏州市",
                        1, 1, 0, 0, 0, "碧螺春", 1L, null, 0L, 0),
                new RegionRow("310000", "上海市", "310100", "上海市",
                        0, 0, 0, 0, 0, null, null, null, null, 0)
        ));

        var page = service.regions(query("2026-12-10", "2026-12-16", "320000", "320500"));

        assertEquals(1L, page.total());
        var row = page.list().get(0);
        assertEquals(1L, row.recommendUsers().longValue());
        assertEquals(1L, row.recommendCount().longValue());
        assertEquals("碧螺春", row.topRecommendTeaName());
        assertFalse(row.recommendInsufficientSample());
        assertEquals(0L, row.favoriteUsers().longValue());
        assertEquals(0L, row.validFavoriteCount().longValue());
        assertNull(row.topFavoriteTeaName());
        assertFalse(row.favoriteInsufficientSample());
    }

    @Test
    void teaRankingShowsSingleUserAndRemovesRowsWithoutUsers() {
        when(mapper.selectTeaRows(any())).thenReturn(List.of(
                new TeaRow(1L, "龙井", "绿茶", 1, 1, 0, 0),
                new TeaRow(2L, "铁观音", "青茶", 5, 5, 2, 2),
                new TeaRow(3L, "白茶", "白茶", 0, 0, 0, 0)
        ));

        var page = service.teaRanking(query("2026-12-10", "2026-12-16", null, null));

        assertEquals(2L, page.total());
        assertEquals(2L, page.list().size());
        assertEquals(2L, page.list().get(0).teaId().longValue());
        assertEquals(1L, page.list().get(1).recommendUsers().longValue());
        assertEquals(0L, page.list().get(1).favoriteUsers().longValue());
        assertFalse(page.list().get(1).favoriteInsufficientSample());
    }

    @Test
    void conversionShowsSingleUserAndRemovesRowsWithoutRecommendations() {
        when(mapper.selectConversionRows(any())).thenReturn(List.of(
                new ConversionRow(7L, "龙井", "绿茶", 1, 1),
                new ConversionRow(8L, "铁观音", "青茶", 4, 2),
                new ConversionRow(9L, "白茶", "白茶", 0, 0)
        ));

        var page = service.conversion(query("2026-12-10", "2026-12-16", null, null));

        assertEquals(2L, page.total());
        assertEquals(7L, page.list().get(0).teaId().longValue());
        assertEquals(new BigDecimal("100.00"), page.list().get(0).conversionRate());
        assertEquals(8L, page.list().get(1).teaId().longValue());
        assertEquals(new BigDecimal("50.00"), page.list().get(1).conversionRate());
    }

    @Test
    void trendFillsMissingDatesAndMasksConversion() {
        when(mapper.selectRecommendTrend(any())).thenReturn(List.of(
                new RecTrendRow(LocalDate.of(2026, 12, 10), 6, 7, 1)
        ));
        when(mapper.selectFavoriteTrend(any())).thenReturn(List.of(
                new FavTrendRow(LocalDate.of(2026, 12, 10), 2, 2, 0, 0)
        ));

        var result = service.trend(query("2026-12-10", "2026-12-11", null, null));

        assertEquals(2, result.points().size());
        assertEquals(new BigDecimal("16.67"), result.points().get(0).conversionRate());
        assertEquals(0L, result.points().get(1).recommendUsers());
        assertEquals(0L, result.points().get(1).convertedUsers().longValue());
        assertNull(result.points().get(1).conversionRate());
        assertFalse(result.points().get(1).conversionInsufficientSample());
    }

    @Test
    void rejectsInvalidQuery() {
        assertCode(400, () -> service.overview(
                new AnalyticsQuery(LocalDate.parse("2026-12-10"), null, null, null,
                        null, null, null, null, null)));
        assertCode(400, () -> service.overview(query("2026-01-01", "2026-04-01", null, null)));
        assertCode(400, () -> service.overview(query("2026-12-10", "2026-12-16", "999999", null)));
        assertCode(400, () -> service.teaRanking(
                new AnalyticsQuery(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-16"),
                        null, null, null, 0L, 10L, null, null)));
        assertCode(400, () -> service.regions(
                new AnalyticsQuery(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-16"),
                        null, null, "city", 1L, 10L, "badField", null)));
    }

    private static AnalyticsQuery query(String start, String end, String province, String city) {
        return new AnalyticsQuery(
                LocalDate.parse(start), LocalDate.parse(end), province, city,
                "city", 1L, 10L, null, null
        );
    }

    private static void assertCode(int code, Executable action) {
        BizException exception = assertThrows(BizException.class, action);
        assertEquals(code, exception.getCode());
    }
}
