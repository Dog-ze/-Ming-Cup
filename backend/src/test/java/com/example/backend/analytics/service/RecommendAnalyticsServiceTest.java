package com.example.backend.analytics.service;

import com.example.backend.analytics.region.RecommendRegionService;
import com.example.backend.analytics.region.RegionSnapshot;
import com.example.backend.mapper.AnalyticsPreferenceMapper;
import com.example.backend.recommend.vo.RecommendationVO;
import com.example.backend.recommend.vo.RecommendResponseVO;
import com.example.backend.security.CurrentUser;
import org.junit.jupiter.api.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecommendAnalyticsServiceTest {
    private final AnalyticsPreferenceMapper preference = mock(AnalyticsPreferenceMapper.class);
    private final RecommendRegionService regions = mock(RecommendRegionService.class);
    private final TeaRecommendLogService writer = mock(TeaRecommendLogService.class);
    private final AnalyticsCaptureMonitor monitor = new AnalyticsCaptureMonitor();
    private final RecommendAnalyticsService service = new RecommendAnalyticsService(preference, regions, writer, monitor);
    private final RecommendResponseVO response = new RecommendResponseVO(null, false,
            List.of(new RecommendationVO(1L, "西湖龙井", "绿茶", null, 85, "适合今日饮用")));

    @BeforeEach void resetUser() { CurrentUser.clear(); }
    @AfterEach void cleanup() { CurrentUser.clear(); }

    private RecommendResponseVO record(RecommendResponseVO input) {
        return service.record(input, null, "北京市", "UNKNOWN", null, null, null);
    }

    @Test void guest() {
        assertSame(response, record(response));
        verifyNoInteractions(preference, regions, writer);
    }

    @Test void disabled() {
        CurrentUser.set(1L);
        when(preference.isEnabled(1L)).thenReturn(false);
        assertSame(response, record(response));
        verifyNoInteractions(regions, writer);
    }

    @Test void enabled() {
        CurrentUser.set(1L);
        RegionSnapshot region = RegionSnapshot.unknown();
        when(preference.isEnabled(1L)).thenReturn(true);
        when(regions.resolve(null, "北京市", "UNKNOWN", null, null, null)).thenReturn(region);
        var recorded = new RecommendResponseVO(null, false,
                List.of(response.recommendations().get(0).withRecommendLogId(100L)));
        when(writer.saveRecommendations(1L, region, response)).thenReturn(recorded);
        assertEquals("100", record(response).recommendations().get(0).recommendLogId());
    }

    @Test void empty() {
        CurrentUser.set(1L);
        var empty = new RecommendResponseVO(null, false, List.of());
        assertSame(empty, record(empty));
        verifyNoInteractions(preference, regions, writer);
    }

    @Test void databaseFailure() {
        CurrentUser.set(1L);
        var unknown = RegionSnapshot.unknown();
        when(preference.isEnabled(1L)).thenReturn(true);
        when(regions.resolve(null, "北京市", "UNKNOWN", null, null, null)).thenReturn(unknown);
        when(writer.saveRecommendations(1L, unknown, response)).thenThrow(new IllegalStateException("测试异常"));
        assertSame(response, record(response));
        assertNull(response.recommendations().get(0).recommendLogId());
        assertEquals(1, monitor.failedRequestsSinceStartup());
    }
}
