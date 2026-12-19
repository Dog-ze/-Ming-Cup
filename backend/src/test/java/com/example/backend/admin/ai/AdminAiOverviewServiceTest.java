package com.example.backend.admin.ai;

import com.example.backend.admin.ai.mapper.AdminAiQueryMapper;
import com.example.backend.admin.ai.mapper.AdminAiStatisticsRow;
import com.example.backend.admin.ai.vo.AdminAiTrendVO;
import com.example.backend.common.BizException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AdminAiOverviewServiceTest {
    private final AdminAiQueryMapper mapper = mock(AdminAiQueryMapper.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-13T16:01:00Z"), ZoneId.of("Asia/Shanghai"));
    private final AdminAiService service = new AdminAiService(mapper, clock);
    private final LocalDate today = LocalDate.of(2026, 12, 14);

    @Test
    void defaultWeekStartsSixDaysBeforeShanghaiToday() {
        var filter = new AdminAiQueryMapper.OverviewFilter(today.minusDays(6).atStartOfDay(),
                today.plusDays(1).atStartOfDay());
        when(mapper.selectOverviewStatistics(filter)).thenReturn(new AdminAiStatisticsRow(8, 5, 2, 1,
                new BigDecimal("400.005"), 3));
        when(mapper.selectOverviewTrend(filter)).thenReturn(List.of(new AdminAiTrendVO(today, 8, 2)));
        var result = service.overview(new AdminAiOverviewQuery(null, null, null));
        assertThat(result.startDate()).isEqualTo(today.minusDays(6));
        assertThat(result.endDate()).isEqualTo(today);
        assertThat(result.trend()).hasSize(7);
        assertThat(result.finishedCount()).isEqualTo(7);
        assertThat(result.successRate()).isEqualByComparingTo("71.43");
        assertThat(result.averageDurationMs()).isEqualByComparingTo("400.01");
        verify(mapper).selectIntentDistribution(filter);
        verify(mapper).selectTeaRanking(filter);
        verify(mapper).selectMissingTeaRanking(filter);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 7, 30})
    void emptyRangeHasZeroPointsAndNoRates(int days) {
        when(mapper.selectOverviewStatistics(any())).thenReturn(new AdminAiStatisticsRow(0, 0, 0, 0, null, 0));
        var result = service.overview(new AdminAiOverviewQuery(days, null, null));
        assertThat(result.trend()).hasSize(days).allMatch(r -> r.totalCount() == 0 && r.failureCount() == 0);
        assertThat(result.successRate()).isNull();
        assertThat(result.averageDurationMs()).isNull();
    }

    @Test
    void processingOnlyAndAllFailedAreDifferent() {
        when(mapper.selectOverviewStatistics(any())).thenReturn(new AdminAiStatisticsRow(3, 0, 0, 3, null, 0),
                new AdminAiStatisticsRow(3, 0, 3, 0, null, 0));
        var query = new AdminAiOverviewQuery(1, null, null);
        assertThat(service.overview(query).successRate()).isNull();
        assertThat(service.overview(query).successRate()).isEqualByComparingTo("0.00");
    }

    @Test
    void fillsGapsAcrossMonthsAndAcceptsNinetyDays() {
        var start = LocalDate.of(2026, 11, 30);
        when(mapper.selectOverviewStatistics(any())).thenReturn(new AdminAiStatisticsRow(2, 1, 1, 0, null, 0));
        when(mapper.selectOverviewTrend(any())).thenReturn(List.of(
                new AdminAiTrendVO(start, 1, 1), new AdminAiTrendVO(start.plusDays(2), 1, 0)));
        var result = service.overview(new AdminAiOverviewQuery(null, start, start.plusDays(89)));
        assertThat(result.trend()).hasSize(90);
        assertThat(result.trend().get(1)).isEqualTo(new AdminAiTrendVO(LocalDate.of(2026, 12, 1), 0, 0));
        assertThat(result.trend().stream().mapToLong(AdminAiTrendVO::totalCount).sum()).isEqualTo(result.totalCount());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 2, 8, 31, 100})
    void invalidShortcut(int days) {
        reject(new AdminAiOverviewQuery(days, null, null));
    }

    @Test
    void rejectInvalidDatesBeforeQuerying() {
        reject(null);
        reject(new AdminAiOverviewQuery(7, today, today));
        reject(new AdminAiOverviewQuery(null, today, null));
        reject(new AdminAiOverviewQuery(null, null, today));
        reject(new AdminAiOverviewQuery(null, today, today.minusDays(1)));
        reject(new AdminAiOverviewQuery(null, today, today.plusDays(90)));
        reject(new AdminAiOverviewQuery(null, LocalDate.MIN, LocalDate.MIN));
    }

    private void reject(AdminAiOverviewQuery query) {
        assertThatThrownBy(() -> service.overview(query)).isInstanceOf(BizException.class);
        verifyNoInteractions(mapper);
    }
}
