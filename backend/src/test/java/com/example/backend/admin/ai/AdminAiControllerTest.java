package com.example.backend.admin.ai;

import com.example.backend.admin.ai.vo.AdminAiLogVO;
import com.example.backend.admin.ai.vo.AdminAiOverviewVO;
import com.example.backend.admin.ai.vo.AdminAiTrendVO;
import com.example.backend.admin.auth.AdminAuthService;
import com.example.backend.admin.auth.AdminJwtService;
import com.example.backend.admin.auth.AdminTokenRevocationService;
import com.example.backend.admin.user.vo.AdminPageVO;
import com.example.backend.common.BizException;
import com.example.backend.common.GlobalExceptionHandler;
import com.example.backend.security.AdminJwtInterceptor;
import com.example.backend.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AdminAiControllerTest {
    private static final String ROOT = "/api/admin/ai/logs";
    private static final String KEY = "test-only-signing-key-for-admin-ai-query-123456";
    private final AdminAiService service = mock(AdminAiService.class);
    private final AdminAuthService auth = mock(AdminAuthService.class);
    private final AdminTokenRevocationService revoked = mock(AdminTokenRevocationService.class);
    private final AdminJwtService jwt = new AdminJwtService(KEY, 8);
    private final String token = "Bearer " + jwt.createToken(1L, "test").token();
    private final AdminAiLogVO row = new AdminAiLogVO(12L, 8L, "chat-001", "IN_SCOPE", "BREW_GUIDE",
            "西湖龙井", "SUCCESS", 0, 2350L, null, null, null, null, null, null, null, null);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.standaloneSetup(new AdminAiController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(new AdminJwtInterceptor(jwt, auth, revoked)).build();
    }

    @Test
    void listBindsFiltersAndReturnsExistingPageFormat() throws Exception {
        when(service.page(any())).thenReturn(new AdminPageVO<>(List.of(row), 1L, 10L, 1L));
        mvc.perform(get(ROOT).header("Authorization", token).param("page", "1").param("pageSize", "10")
                        .param("intent", "BREW_GUIDE").param("startDate", "2026-12-13"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.page").value(1)).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.list[0].teaName").value("西湖龙井"));
        verify(auth).ensureEnabled(1L);
        verify(service).page(new AdminAiLogQuery(1L, 10L, null, null, null, null, "BREW_GUIDE",
                null, LocalDate.of(2026, 12, 13), null));
    }

    @Test
    void adminCanQueryErrorsAndSummary() throws Exception {
        when(service.errorPage(any())).thenReturn(new AdminPageVO<>(List.of(),1L,10L,0L));
        when(service.errorSummary(any())).thenReturn(new com.example.backend.admin.ai.vo.AdminAiErrorSummaryVO(3,1,1,1));
        mvc.perform(get("/api/admin/ai/errors").header("Authorization",token).param("errorType","FAILED"))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.total").value(0));
        verify(service).errorPage(new AdminAiErrorQuery(null,null,null,null,"FAILED",null,null,null,null));
        mvc.perform(get("/api/admin/ai/errors/summary").header("Authorization",token))
                .andExpect(jsonPath("$.data.timeoutPendingCount").value(1));
    }

    @Test
    void detailsExcludeContent() throws Exception {
        when(service.detail(12L)).thenReturn(row);
        mvc.perform(get(ROOT + "/12").header("Authorization", token))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.id").value(12))
                .andExpect(jsonPath("$.data.query").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.message").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.answer").doesNotHaveJsonPath());
    }

    @Test
    void notFoundUsesBusinessCode() throws Exception {
        when(service.detail(999L)).thenThrow(new BizException(404, "问答记录不存在"));
        mvc.perform(get(ROOT + "/999").header("Authorization", token))
                .andExpect(jsonPath("$.code").value(404));
    }

    @ParameterizedTest
    @ValueSource(strings = {ROOT, ROOT + "/12", "/api/admin/ai/errors", "/api/admin/ai/errors/summary",
            "/api/admin/ai/overview"})
    void missingInvalidUserAndRevokedCredentialsNeverReachService(String path) throws Exception {
        mvc.perform(get(path)).andExpect(jsonPath("$.code").value(40101));
        // 即使使用同一测试密钥，普通用户令牌也不能通过管理员类型检查。
        String user = new JwtService(KEY, 8).createToken(8L, "user");
        mvc.perform(get(path).header("Authorization", "Bearer " + user)).andExpect(jsonPath("$.code").value(40101));
        mvc.perform(get(path).header("Authorization", "Bearer invalid")).andExpect(jsonPath("$.code").value(40101));
        when(revoked.isRevoked(anyString())).thenReturn(true);
        mvc.perform(get(path).header("Authorization", token)).andExpect(jsonPath("$.code").value(40101));
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"?page=abc", "?startDate=2026-13-40", "/abc"})
    void malformedInputIsNotServerError(String suffix) throws Exception {
        mvc.perform(get(ROOT + suffix).header("Authorization", token)).andExpect(jsonPath("$.code").value(400));
        verifyNoInteractions(service);
    }

    @Test
    void overviewBindsDatesAndUsesAdminResponseFormat() throws Exception {
        var date = LocalDate.of(2026, 12, 14);
        var overview = new AdminAiOverviewVO(date, date, 8, 7, 5, 2, 1, new BigDecimal("71.43"),
                new BigDecimal("400.00"), 3, List.of(new AdminAiTrendVO(date, 8, 2)),
                List.of(), List.of(), List.of());
        when(service.overview(any())).thenReturn(overview);
        mvc.perform(get("/api/admin/ai/overview").header("Authorization", token).param("days", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.totalCount").value(8))
                .andExpect(jsonPath("$.data.successRate").value(71.43))
                .andExpect(jsonPath("$.data.averageDurationMs").value(400.0))
                .andExpect(jsonPath("$.data.trend[0].failureCount").value(2))
                .andExpect(jsonPath("$.data.missingTeaRanking").isArray());
        verify(service).overview(new AdminAiOverviewQuery(1, null, null));
        verify(auth).ensureEnabled(1L);
        mvc.perform(get("/api/admin/ai/overview").header("Authorization", token)
                        .param("startDate", "2026-12-14").param("endDate", "2026-12-14"))
                .andExpect(jsonPath("$.code").value(0));
        verify(service).overview(new AdminAiOverviewQuery(null, date, date));
    }

    @ParameterizedTest
    @ValueSource(strings = {"?days=abc", "?startDate=2026-13-40", "?endDate=invalid"})
    void malformedOverviewRequest(String suffix) throws Exception {
        mvc.perform(get("/api/admin/ai/overview" + suffix).header("Authorization", token))
                .andExpect(jsonPath("$.code").value(400));
        verifyNoInteractions(service);
    }

    @Test
    void bindsOverviewDrillDownFilters() throws Exception {
        when(service.page(any())).thenReturn(new AdminPageVO<>(List.of(), 1L, 10L, 0L));
        mvc.perform(get(ROOT).header("Authorization", token).param("page", "1").param("pageSize", "10")
                        .param("teaName", "龙井").param("exactTeaName", "true").param("hasDuration", "true")
                        .param("statusGroup", "FINISHED").param("startDate", "2026-12-01").param("endDate", "2026-12-14"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
        verify(service).page(new AdminAiLogQuery(1L, 10L, null, null, "龙井", null, null, null,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 14), "FINISHED", true, true));
    }

    @Test
    void bindsFailedOnlyForBothErrorEndpoints() throws Exception {
        var query = new AdminAiErrorQuery(null, null, null, null, null, null, null, null, null, true);
        for (String suffix : List.of("/errors", "/errors/summary")) {
            mvc.perform(get("/api/admin/ai" + suffix).header("Authorization", token).param("failedOnly", "true"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
        }
        verify(service).errorPage(query);
        verify(service).errorSummary(query);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/logs?exactTeaName=abc", "/logs?hasDuration=abc", "/errors?failedOnly=abc",
            "/errors/summary?failedOnly=abc"})
    void malformedFilterBooleansAreRejected(String suffix) throws Exception {
        mvc.perform(get("/api/admin/ai" + suffix).header("Authorization", token))
                .andExpect(jsonPath("$.code").value(400));
        verifyNoInteractions(service);
    }
}
