package com.example.backend.admin.ai.settlement;

import com.example.backend.admin.ai.settlement.vo.AdminAiSettlementVO;
import com.example.backend.admin.auth.AdminAuthService;
import com.example.backend.admin.auth.AdminJwtService;
import com.example.backend.admin.auth.AdminTokenRevocationService;
import com.example.backend.admin.user.vo.AdminPageVO;
import com.example.backend.common.GlobalExceptionHandler;
import com.example.backend.security.AdminJwtInterceptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdminAiSettlementControllerTest {
    private static final String ROOT = "/api/admin/ai/settlements";
    private static final String KEY = "test-only-signing-key-for-admin-settlement-123456";
    private final AdminAiSettlementService service = mock(AdminAiSettlementService.class);
    private final AdminAuthService auth = mock(AdminAuthService.class);
    private final AdminTokenRevocationService revoked = mock(AdminTokenRevocationService.class);
    private final AdminJwtService jwt = new AdminJwtService(KEY, 8);
    private final String token = "Bearer " + jwt.createToken(1L, "test").token();
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.standaloneSetup(new AdminAiSettlementController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(new AdminJwtInterceptor(jwt, auth, revoked)).build();
    }

    @Test
    void listBindsReadOnlyFiltersAndReturnsExistingPageFormat() throws Exception {
        when(service.page(any())).thenReturn(new AdminPageVO<AdminAiSettlementVO>(
                List.of(), 1L, 10L, 0L));

        mvc.perform(get(ROOT).header("Authorization", token)
                        .param("page", "1").param("pageSize", "10").param("userId", "8")
                        .param("requestId", "req_001").param("status", "refund_pending")
                        .param("onlyAbnormal", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.list").isArray());

        verify(auth).ensureEnabled(1L);
        verify(service).page(new AdminAiSettlementQuery(
                1L, 10L, 8L, "req_001", "refund_pending", true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"?page=abc", "?pageSize=1000x", "?onlyAbnormal=maybe", "?userId=no"})
    void malformedFiltersReturnClientErrorInsteadOfServerErrorWithoutQuerying(String suffix) throws Exception {
        mvc.perform(get(ROOT + suffix).header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(service);
    }

    @Test
    void malformedDetailIdIsRejectedWithoutQuerying() throws Exception {
        mvc.perform(get(ROOT + "/abc").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(service);
    }

    @Test
    void adminAuthenticationIsStillRequiredAndInvalidTokensNeverReachTheQuery() throws Exception {
        mvc.perform(get(ROOT)).andExpect(jsonPath("$.code").value(40101));
        mvc.perform(get(ROOT).header("Authorization", "Bearer invalid"))
                .andExpect(jsonPath("$.code").value(40101));
        when(revoked.isRevoked(anyString())).thenReturn(true);
        mvc.perform(get(ROOT).header("Authorization", token)).andExpect(jsonPath("$.code").value(40101));

        verifyNoInteractions(service);
    }
}
