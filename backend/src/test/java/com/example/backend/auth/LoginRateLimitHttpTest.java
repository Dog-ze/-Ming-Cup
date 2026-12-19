package com.example.backend.auth;

import com.example.backend.admin.auth.AdminAuthController;
import com.example.backend.admin.auth.AdminAuthService;
import com.example.backend.admin.auth.AdminJwtService;
import com.example.backend.admin.auth.AdminTokenRevocationService;
import com.example.backend.admin.operationlog.AdminOperationLogService;
import com.example.backend.common.GlobalExceptionHandler;
import com.example.backend.entity.AdminUser;
import com.example.backend.entity.User;
import com.example.backend.mapper.AdminUserMapper;
import com.example.backend.mapper.UserMapper;
import com.example.backend.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class LoginRateLimitHttpTest {
    private static final Instant EXPIRES_AT = Instant.parse("2027-01-01T00:00:00Z");

    private final UserMapper users = mock(UserMapper.class);
    private final AdminUserMapper admins = mock(AdminUserMapper.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final JwtService jwt = mock(JwtService.class);
    private final AdminJwtService adminJwt = mock(AdminJwtService.class);
    private final AdminOperationLogService operationLog = mock(AdminOperationLogService.class);

    private final User user = new User();
    private final AdminUser admin = new AdminUser();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        LoginRateLimiter limiter = new LoginRateLimiter(new LoginRateLimitProperties(true, null, null));
        AuthService auth = new AuthService(users, encoder, jwt, limiter);
        AdminAuthService adminAuth = new AdminAuthService(admins, encoder, adminJwt,
                mock(AdminTokenRevocationService.class), operationLog, limiter);
        mvc = MockMvcBuilders.standaloneSetup(new AuthController(auth), new AdminAuthController(adminAuth))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        user.setId(7L);
        user.setUsername("tea-user");
        user.setStatus(1);
        user.setPasswordHash("user-hash");
        admin.setId(7L);
        admin.setUsername("admin");
        admin.setStatus(1);
        admin.setPasswordHash("admin-hash");

        when(users.selectOne(any())).thenReturn(user);
        when(admins.selectOne(any())).thenReturn(admin);
        when(encoder.matches("correct-password", "user-hash")).thenReturn(true);
        when(encoder.matches("correct-password", "admin-hash")).thenReturn(true);
        when(jwt.createTokenResult(7L, "tea-user")).thenReturn(new JwtService.TokenResult("user-token", EXPIRES_AT));
        when(adminJwt.createToken(7L, "admin")).thenReturn(new AdminJwtService.TokenResult("admin-token", EXPIRES_AT));
    }

    @Test
    void loginReturnsExistingTokensAndRecordsAdminOperation() throws Exception {
        userLogin("phone", "13800138000", "correct-password", "192.0.2.1").andExpect(jsonPath("$.data.token").value("user-token"));
        adminLogin("correct-password").andExpect(jsonPath("$.data.token").value("admin-token"));
        verify(operationLog).record(7L, "auth", "login", 7L, Map.of());
    }

    @Test
    void phoneAndEmailShareAccountLimitAcrossSourcesWhileAdminRemainsAvailable() throws Exception {
        for (int i = 0; i < 5; i++) {
            userLogin("phone", "13800138000", "wrong-password", "192.0.2.1").andExpect(jsonPath("$.code").value(40102));
        }
        userLogin("email", " TEA@EXAMPLE.COM ", "correct-password", "192.0.2.2")
                .andExpect(jsonPath("$.code").value(42902))
                .andExpect(jsonPath("$.msg").value("登录失败次数过多，请 10 分钟后重试"));
        adminLogin("correct-password").andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void adminIsThrottledWithoutAffectingUserOnSameSource() throws Exception {
        for (int i = 0; i < 5; i++) {
            adminLogin("wrong-password").andExpect(jsonPath("$.code").value(40102));
        }
        adminLogin("correct-password").andExpect(jsonPath("$.code").value(42902));
        userLogin("phone", "13800138000", "correct-password", "192.0.2.1").andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void databaseErrorReturnsSourceQuotaAndDisabledUserDoesNotConsumeFailures() throws Exception {
        when(users.selectOne(any())).thenThrow(new DataAccessResourceFailureException("database unavailable")).thenReturn(user);
        userLogin("phone", "13800138000", "correct-password", "192.0.2.1").andExpect(jsonPath("$.code").value(500));

        user.setStatus(0);
        for (int i = 0; i < 5; i++) {
            userLogin("email", "tea@example.com", "correct-password", "192.0.2.1").andExpect(jsonPath("$.code").value(40103));
        }
        user.setStatus(1);
        userLogin("email", "tea@example.com", "correct-password", "192.0.2.1").andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void sourceBudgetStopsDatabaseLookupsAndIgnoresUntrustedForwardingHeaders() throws Exception {
        when(users.selectOne(any())).thenReturn(null);
        for (int i = 0; i < 30; i++) {
            userLogin("email", "unknown-" + i + "@example.com", "wrong-password", "192.0.2.1")
                    .andExpect(jsonPath("$.code").value(40102));
        }
        mvc.perform(post("/api/auth/login")
                        .with(request -> {
                            request.setRemoteAddr("192.0.2.1");
                            return request;
                        })
                        .header("X-Forwarded-For", "203.0.113.99")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"loginType":"email","account":"new@example.com","password":"wrong-password"}
                                """))
                .andExpect(jsonPath("$.code").value(42902));
        verify(users, times(30)).selectOne(any());

        when(users.selectOne(any())).thenReturn(user);
        userLogin("email", "tea@example.com", "correct-password", "192.0.2.2").andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void springBindsPolicyDurationsAndEnabledSwitch() {
        new ApplicationContextRunner().withUserConfiguration(LoginRateLimiter.class)
                .withPropertyValues("app.login-rate-limit.enabled=false",
                        "app.login-rate-limit.admin.max-failures=6",
                        "app.login-rate-limit.admin.max-source-failures=16",
                        "app.login-rate-limit.admin.max-concurrent=2",
                        "app.login-rate-limit.admin.window=13m",
                        "app.login-rate-limit.admin.cooldown=9m")
                .run(context -> {
                    LoginRateLimitProperties properties = context.getBean(LoginRateLimitProperties.class);
                    assertThat(properties.enabled()).isFalse();
                    assertThat(properties.user().maxFailures()).isEqualTo(5);
                    assertThat(properties.admin().maxFailures()).isEqualTo(6);
                    assertThat(properties.admin().window().toMinutes()).isEqualTo(13);
                    assertThat(properties.admin().cooldown().toMinutes()).isEqualTo(9);
                    assertThat(context).hasSingleBean(LoginRateLimiter.class);
                });
    }

    private ResultActions userLogin(String type, String account, String password, String source) throws Exception {
        return mvc.perform(post("/api/auth/login")
                        .with(request -> {
                            request.setRemoteAddr(source);
                            return request;
                        })
                        .header("X-Forwarded-For", "203.0.113." + (source.endsWith(".1") ? "2" : "1"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"loginType":"%s","account":"%s","password":"%s"}
                                """.formatted(type, account, password)))
                .andExpect(status().isOk());
    }

    private ResultActions adminLogin(String password) throws Exception {
        return mvc.perform(post("/api/admin/auth/login")
                        .with(request -> {
                            request.setRemoteAddr("192.0.2.1");
                            return request;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"admin","password":"%s"}
                                """.formatted(password)))
                .andExpect(status().isOk());
    }
}
