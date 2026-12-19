package com.example.backend.admin.ai;

import com.example.backend.admin.ai.mapper.AdminAiQueryMapper;
import com.example.backend.common.BizException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class AdminAiFilterServiceTest {
    private final AdminAiQueryMapper mapper = mock(AdminAiQueryMapper.class);
    private final AdminAiService service = new AdminAiService(mapper,
            Clock.fixed(Instant.parse("2026-12-14T06:30:00Z"), ZoneId.of("Asia/Shanghai")));

    private AdminAiLogQuery query(String tea, String status, String group, Boolean exact, Boolean duration) {
        return new AdminAiLogQuery(1L, 10L, null, null, tea, null, null, status, null, null, group, exact, duration);
    }

    @ParameterizedTest
    @ValueSource(strings = {"NORMAL", "FAILED_ONLY", "FINISHED"})
    void acceptsGroups(String group) {
        service.page(query(null, null, group, null, null));
        verify(mapper).count(new AdminAiQueryMapper.Filter(null, null, null, null, null, null,
                null, null, group, false, false));
    }

    @Test
    void normalizesGroupTeaAndFlags() {
        service.page(query(" 龙井 ", null, " finished ", true, true));
        verify(mapper).count(new AdminAiQueryMapper.Filter(null, null, "龙井", null, null, null,
                null, null, "FINISHED", true, true));
    }

    @Test
    void oldConstructorAndExplicitFalseKeepFuzzySearch() {
        service.page(new AdminAiLogQuery(1L, 10L, null, null, "龙井", null, null, null, null, null));
        service.page(query("龙井", null, null, false, false));
        verify(mapper, times(2)).count(new AdminAiQueryMapper.Filter(null, null, "龙井", null,
                null, null, null, null));
    }

    @Test
    void rejectsUnknownGroupAndConflictingConditionsBeforeQuery() {
        reject(query(null, null, "UNKNOWN", null, null));
        reject(query(null, "SUCCESS", "NORMAL", null, null));
        reject(query(null, null, null, true, null));
        reject(query("  ", null, null, true, null));
    }

    private void reject(AdminAiLogQuery query) {
        assertThatThrownBy(() -> service.page(query)).isInstanceOf(BizException.class);
        verifyNoInteractions(mapper);
    }

    @Test
    void failureListAndSummaryShareTheSameFilter() {
        var query = new AdminAiErrorQuery(null, null, null, null, " failed ", null, null, null, null, true);
        var filter = new AdminAiQueryMapper.ErrorFilter(null, null, "FAILED", null, null,
                null, null, LocalDateTime.of(2026, 12, 14, 14, 28), true);
        service.errorPage(query);
        service.errorSummary(query);
        verify(mapper).countErrors(filter);
        verify(mapper).selectErrorSummary(filter);
    }

    @Test
    void timeoutConflictsWithFailedOnly() {
        var query = new AdminAiErrorQuery(null, null, null, null, " timeout_pending ", null, null,
                null, null, true);
        assertThatThrownBy(() -> service.errorPage(query)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.errorSummary(query)).isInstanceOf(BizException.class);
        verifyNoInteractions(mapper);
    }
}
