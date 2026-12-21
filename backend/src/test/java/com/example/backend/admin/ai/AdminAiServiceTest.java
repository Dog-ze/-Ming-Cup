package com.example.backend.admin.ai;

import com.example.backend.admin.ai.mapper.AdminAiQueryMapper;
import com.example.backend.admin.ai.vo.AdminAiLogVO;
import com.example.backend.common.BizException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class AdminAiServiceTest {
    private final AdminAiQueryMapper mapper = mock(AdminAiQueryMapper.class);
    private final AdminAiService service = new AdminAiService(mapper, java.time.Clock.systemUTC());
    private final LocalDate day = LocalDate.of(2026, 12, 13);
    private final AdminAiLogVO row = new AdminAiLogVO(1L, 8L, "chat-001", "IN_SCOPE", "BREW_GUIDE",
            "西湖龙井", "SUCCESS", 1, 2300L, null, null, day.atStartOfDay(), day.atTime(0, 0, 3), "CLASSIFY", "EMPTY_RESPONSE", 100L, 500);

    private AdminAiLogQuery query(Long page, Long size) {
        return new AdminAiLogQuery(page, size, null, null, null, null, null, null, null, null);
    }

    @Test
    void defaultsAndEmptyFilters() {
        when(mapper.count(any())).thenReturn(1L);
        when(mapper.selectPage(any(), eq(0L), eq(10L))).thenReturn(List.of(row));
        var result = service.page(query(null, null));
        assertThat(result.page()).isOne();
        assertThat(result.pageSize()).isEqualTo(10L);
        assertThat(result.total()).isOne();
        assertThat(result.list()).containsExactly(row);
    }

    @Test
    void sameNormalizedConditionsForTotalAndPage() {
        var filter = new AdminAiQueryMapper.Filter(8L, "chat-001", "龙井", "IN_SCOPE", "BREW_GUIDE",
                "SUCCESS", day.atStartOfDay(), day.plusDays(1).atStartOfDay());
        when(mapper.count(filter)).thenReturn(11L);
        when(mapper.selectPage(filter, 10L, 10L)).thenReturn(List.of(row));
        var result = service.page(new AdminAiLogQuery(2L, 10L, 8L, " chat-001 ", " 龙井 ",
                "in_scope", "brew_guide", "success", day, day));
        assertThat(result.total()).isEqualTo(11L);
        assertThat(result.list()).containsExactly(row);
    }

    @ParameterizedTest
    @CsvSource({"1,0", "3,12"})
    void emptyOrBeyondLastPage(long page, long count) {
        when(mapper.count(any())).thenReturn(count);
        var result = service.page(query(page, 10L));
        assertThat(result.list()).isEmpty();
        assertThat(result.total()).isEqualTo(count);
        verify(mapper, never()).selectPage(any(), anyLong(), anyLong());
    }

    @ParameterizedTest
    @CsvSource({"0,10", "1,0", "1,101", "9223372036854775807,100"})
    void invalidPaging(long page, long size) {
        reject(query(page, size));
    }

    @ParameterizedTest
    @CsvSource({"-1,,,,", "1,'bad request',,,", "1,,unknown,,", "1,,,unknown,", "1,,,,unknown"})
    void invalidFilters(Long user, String request, String scope, String intent, String status) {
        reject(new AdminAiLogQuery(null, null, user, request, null, scope, intent, status, null, null));
    }

    @Test
    void overlongTeaAndReversedDates() {
        reject(new AdminAiLogQuery(null, null, null, null, "茶".repeat(101), null, null, null, null, null));
        reject(new AdminAiLogQuery(null, null, null, null, null, null, null, null, day, day.minusDays(1)));
    }

    @Test
    void detailByIdAndMissingRecord() {
        when(mapper.selectDetail(1L)).thenReturn(row);
        assertThat(service.detail(1L)).isEqualTo(row);
        assertThatThrownBy(() -> service.detail(999L)).isInstanceOfSatisfying(BizException.class,
                e -> assertThat(e.getCode()).isEqualTo(404));
        assertThatThrownBy(() -> service.detail(0L)).isInstanceOfSatisfying(BizException.class,
                e -> assertThat(e.getCode()).isEqualTo(400));
    }

    private void reject(AdminAiLogQuery query) {
        assertThatThrownBy(() -> service.page(query)).isInstanceOfSatisfying(BizException.class,
                e -> assertThat(e.getCode()).isEqualTo(400));
        verifyNoInteractions(mapper);
    }
}
