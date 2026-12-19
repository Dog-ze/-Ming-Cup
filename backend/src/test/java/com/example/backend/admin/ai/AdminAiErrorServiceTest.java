package com.example.backend.admin.ai;

import com.example.backend.admin.ai.mapper.AdminAiQueryMapper;
import com.example.backend.common.BizException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.time.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AdminAiErrorServiceTest {
    private final AdminAiQueryMapper mapper = mock(AdminAiQueryMapper.class);
    private final AdminAiService service = new AdminAiService(mapper,
            Clock.fixed(Instant.parse("2026-12-14T06:30:00.000999Z"), ZoneId.of("Asia/Shanghai")));

    @Test
    void normalizesFiltersAndUsesBusinessTime() {
        var query = new AdminAiErrorQuery(null,null,1L," Req-1 "," failed "," answer "," test_code ",null,null);
        var page = service.errorPage(query);
        assertThat(page.page()).isOne();
        assertThat(page.pageSize()).isEqualTo(10);
        var filter = new AdminAiQueryMapper.ErrorFilter(1L,"Req-1","FAILED","ANSWER","TEST_CODE",
                null,null,LocalDateTime.of(2026,12,14,14,28));
        verify(mapper).countErrors(filter);
        service.errorSummary(query);
        verify(mapper).selectErrorSummary(filter);
    }

    @ParameterizedTest
    @CsvSource({"0,10,,,,", "1,101,,,,", "9223372036854775807,10,,,,", "1,10,-1,,,",
            "1,10,,PROCESSING,,", "1,10,,,bad,", "1,10,,,,A%"})
    void rejectsInvalidFilters(long page, long size, Long user, String type, String stage, String code) {
        var q = new AdminAiErrorQuery(page,size,user,null,type,stage,code,null,null);
        assertThatThrownBy(() -> service.errorPage(q)).isInstanceOf(BizException.class);
        verifyNoInteractions(mapper);
    }
}
