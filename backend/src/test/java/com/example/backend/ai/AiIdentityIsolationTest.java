package com.example.backend.ai;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.backend.ai.dto.AiChatRequest;
import com.example.backend.entity.Questionnaire;
import com.example.backend.entity.TeaRecommendLog;
import com.example.backend.entity.User;
import com.example.backend.mapper.AnalyticsPreferenceMapper;
import com.example.backend.mapper.PairingStoreMapper;
import com.example.backend.mapper.QuestionnaireMapper;
import com.example.backend.mapper.TeaMapper;
import com.example.backend.mapper.TeaRecommendLogMapper;
import com.example.backend.mapper.UserMapper;
import com.example.backend.security.CurrentUser;
import com.example.backend.security.JwtService;
import com.example.backend.weather.client.OpenMeteoClient;
import com.example.backend.weather.vo.WeatherResponse;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** 单个 Tomcat 请求线程，真实 HTTP 和 SSE。只替换外部依赖、持久层和 AI 服务。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "server.tomcat.threads.max=1", "server.tomcat.threads.min-spare=1",
        "spring.threads.virtual.enabled=false", "spring.flyway.enabled=false",
        "spring.datasource.url=jdbc:mysql://127.0.0.1:1/s01_test", "spring.sql.init.mode=never",
        "app.jwt.secret=integration-test-only-key-for-s01-0123456789", "app.jwt.expire-hours=1",
        "ADMIN_JWT_SECRET=integration-test-only-admin-key-for-s01-0123456789",
        "app.weather.default-city=默认城市", "app.weather.default-longitude=120",
        "app.weather.default-latitude=30"
})
@Import(AiIdentityIsolationTest.Probe.class)
@Timeout(50)
class AiIdentityIsolationTest {
    private static final long A = 42L, B = 84L;
    private static final String STREAM = "/api/ai/chat/stream";
    private static final String BODY = "{\"message\":\"tea\",\"requestId\":\"s01-test\"}";
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();

    @Value("${local.server.port}") int port;
    @Autowired JwtService jwt;
    @Autowired ObjectMapper json;
    @Autowired Probe probe;
    @MockitoBean AiChatService chat;
    @MockitoBean UserMapper users;
    @MockitoBean QuestionnaireMapper forms;
    @MockitoBean TeaMapper teas;
    @MockitoBean AnalyticsPreferenceMapper preferences;
    @MockitoBean TeaRecommendLogMapper logs;
    @MockitoBean PairingStoreMapper stores;
    @MockitoBean OpenMeteoClient weather;
    @MockitoBean PlatformTransactionManager transactions;

    private final CountDownLatch release = new CountDownLatch(1);
    private final CompletableFuture<Worker> worker = new CompletableFuture<>();
    private final CompletableFuture<Boolean> writeFailed = new CompletableFuture<>();
    private final List<Long> queriedForms = new CopyOnWriteArrayList<>();
    private Thread reused;

    record Worker(Long argument, Long threadIdentity, Thread thread) {}
    record Visit(String path, Thread thread, Long before, Long after, boolean async) {}

    /** 在拦截器之外观察，不主动清理身份，避免测试替业务代码修复问题。 */
    static class Probe implements Filter {
        final BlockingQueue<Visit> visits = new LinkedBlockingQueue<>();

        @Override
        public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain)
                throws IOException, ServletException {
            HttpServletRequest request = (HttpServletRequest) req;
            boolean initial = request.getDispatcherType() == DispatcherType.REQUEST;
            Long before = CurrentUser.idOrNull();
            try {
                chain.doFilter(req, res);
            } finally {
                if (initial) {
                    visits.add(new Visit(request.getRequestURI(), Thread.currentThread(),
                            before, CurrentUser.idOrNull(), request.isAsyncStarted()));
                }
            }
        }
    }

    @BeforeEach
    void fixtures() {
        probe.visits.clear();
        when(users.selectById(A)).thenReturn(user(A, "广州市", "113.26", "23.13"));
        when(users.selectById(B)).thenReturn(user(B, "北京市", "116.40", "39.90"));
        when(weather.fetch(anyString(), any(), any())).thenAnswer(call ->
                new WeatherResponse(call.getArgument(0), call.getArgument(1), call.getArgument(2),
                        BigDecimal.TEN, 60, "晴", "mild", "mock", OffsetDateTime.now()));

        // 在 Mapper 被替换时仍解析真实 MyBatis-Plus 查询条件，按查询中的 ID 返回问卷。
        if (TableInfoHelper.getTableInfo(Questionnaire.class) == null) {
            var builder = new MapperBuilderAssistant(new com.baomidou.mybatisplus.core.MybatisConfiguration(), "s01");
            builder.setCurrentNamespace(QuestionnaireMapper.class.getName());
            TableInfoHelper.initTableInfo(builder, Questionnaire.class);
        }
        when(forms.selectOne(any())).thenAnswer(call -> {
            LambdaQueryWrapper<Questionnaire> query = call.getArgument(0);
            String sql = query.getSqlSegment();
            if (!sql.contains("user_id") || query.getParamNameValuePairs().size() != 1) {
                throw new IllegalStateException("问卷查询缺少唯一用户条件");
            }
            Long id = (Long) query.getParamNameValuePairs().values().iterator().next();
            queriedForms.add(id);
            Questionnaire q = new Questionnaire();
            q.setUserId(id);
            q.setPurpose(0);
            q.setFlavorPreference(id == A ? 0 : 2);
            q.setInsomnia(0);
            q.setConstitutionType(0);
            q.setStrengthPreference(0);
            return q;
        });
        when(teas.selectHomeTea(any(), any(), any(), any(), any(), any(), anyBoolean(), any()))
                .thenAnswer(call -> {
                    Long feedbackUser = call.getArgument(0);
                    assertThat(feedbackUser).isEqualTo(CurrentUser.idOrNull());
                    String flavor = call.getArgument(3);
                    var tea = new TeaMapper.HomeTea();
                    tea.setId(1L);
                    tea.setCategory(flavor == null ? "白茶" : "清淡鲜爽".equals(flavor) ? "绿茶" : "红茶");
                    tea.setName(tea.getCategory());
                    tea.setEffectTags("[]");
                    tea.setFlavorTags("[]");
                    return List.of(tea);
                });
        when(preferences.isEnabled(anyLong())).thenReturn(true);
        when(preferences.lockEnabled(anyLong())).thenReturn(1);
        when(logs.findLogId(any())).thenReturn(1001L);
        when(stores.selectList(any())).thenAnswer(call -> {
            if (CurrentUser.idOrNull() != null) throw new IllegalStateException("游客店铺请求带入身份");
            return List.of();
        });
    }

    private User user(long id, String city, String lon, String lat) {
        User user = new User();
        user.setId(id);
        user.setStatus(1);
        user.setCity(city);
        user.setLongitude(new BigDecimal(lon));
        user.setLatitude(new BigDecimal(lat));
        return user;
    }

    private Visit checkVisit(String path) throws Exception {
        Visit visit = probe.visits.poll(8, TimeUnit.SECONDS);
        assertThat(visit).isNotNull();
        assertThat(visit.path()).isEqualTo(path);
        if (reused == null) reused = visit.thread();
        assertThat(visit.thread()).isSameAs(reused);
        assertThat(visit.before()).as("进入拦截器前 %s", path).isNull();
        assertThat(visit.after()).as("返回容器时 %s", path).isNull();
        return visit;
    }

    private String token(long id) {
        return "Bearer " + jwt.createToken(id, "user_" + id);
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
    }

    private JsonNode get(String path, String auth) throws Exception {
        var req = request(path);
        if (auth != null) req.header("Authorization", auth);
        var response = CLIENT.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).isEqualTo(200);
        checkVisit(path.split("\\?")[0]);
        JsonNode body = json.readTree(response.body());
        assertThat(body.path("code").asInt(-1)).as(response.body()).isZero();
        return body.path("data");
    }

    @Test
    void acceptsRepeatedExclusionsWithoutTrustingCallerIdentity() throws Exception {
        var guest = get("/api/recommend?excludeTeaIds=2,3&excludeTeaIds=3&userId=42", null);
        assertThat(guest.path("personalized").asBoolean()).isFalse();
        assertThat(guest.has("hasMore")).isTrue();
        verify(teas).selectHomeTea(isNull(), any(), any(), any(), any(), any(), eq(false), eq(List.of(2L, 3L)));
        get("/api/recommend?excludeTeaIds=", null);
        verify(teas).selectHomeTea(isNull(), any(), any(), any(), any(), any(), eq(false), eq(List.of()));
        var bad = CLIENT.send(request("/api/recommend?excludeTeaIds=abc").build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        checkVisit("/api/recommend");
        assertThat(json.readTree(bad.body()).path("code").asInt()).isEqualTo(400);
    }

    private void recommendation(String auth, String city, String category) throws Exception {
        JsonNode response = get("/api/recommend", auth);
        assertThat(response.path("personalized").asBoolean()).isEqualTo(auth != null);
        assertThat(response.path("weather").path("city").asString()).isEqualTo(city);
        JsonNode tea = response.path("recommendations").get(0);
        assertThat(tea.path("category").asString()).isEqualTo(category);
        if (auth != null) assertThat(tea.path("recommendLogId").asString()).isEqualTo("1001");
    }

    private void holdStream(boolean fail, boolean disconnect) {
        when(chat.startStream(anyLong(), any(AiChatRequest.class), any(), anyLong())).thenAnswer(call -> {
            Consumer<String> delta = call.getArgument(2);
            worker.complete(new Worker(call.getArgument(0), CurrentUser.idOrNull(), Thread.currentThread()));
            delta.accept("started");
            if (!release.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("test gate timed out");
            if (fail) throw new DeepSeekException("READ_TIMEOUT", "simulated timeout");
            if (disconnect) {
                try {
                    for (int i = 0; i < 8; i++) delta.accept("x".repeat(8192));
                    writeFailed.complete(false);
                } catch (IllegalStateException expected) {
                    writeFailed.complete(true);
                    throw expected;
                }
            }
            return org.mockito.Mockito.mock(AiChatDelivery.class);
        });
    }

    private void checkAsyncStart() throws Exception {
        assertThat(checkVisit(STREAM).async()).isTrue();
        Worker observed = worker.get(8, TimeUnit.SECONDS);
        assertThat(observed.argument()).isEqualTo(A);
        assertThat(observed.threadIdentity()).isNull();
        assertThat(observed.thread()).isNotSameAs(reused);
    }

    private CompletableFuture<HttpResponse<String>> start(boolean fail) {
        holdStream(fail, false);
        return CLIENT.sendAsync(request(STREAM).header("Authorization", token(A))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(BODY)).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @Test
    void sameThreadSeparatesAAnonymousWeatherStoresAndBWhileAnswering() throws Exception {
        recommendation(token(A), "广州市", "绿茶");
        var response = start(false);
        try {
            checkAsyncStart();
            clearInvocations(users, preferences);
            recommendation(null, "默认城市", "白茶");
            assertThat(get("/api/weather", null).path("city").asString()).isEqualTo("默认城市");
            assertThat(get("/api/pairing/stores/nearby?teaCategory=%E7%BB%BF%E8%8C%B6&foodName=cake", null)
                    .path("stores").isArray()).isTrue();
            verify(stores).selectList(any());
            verifyNoInteractions(users, preferences);
            assertThat(queriedForms).containsExactly(A);
            recommendation(token(B), "北京市", "红茶");
            verify(users, never()).selectById(A);
            assertThat(queriedForms).containsExactly(A, B);
            var rows = ArgumentCaptor.forClass(TeaRecommendLog.class);
            verify(logs, times(2)).upsert(rows.capture());
            assertThat(rows.getAllValues()).extracting(TeaRecommendLog::getUserId).containsExactly(A, B);
            assertThat(rows.getAllValues()).extracting(TeaRecommendLog::getCategorySnapshot)
                    .containsExactly("绿茶", "红茶");
            assertThat(response).isNotDone();
        } finally {
            release.countDown();
        }
        assertThat(response.get(10, TimeUnit.SECONDS).body()).contains("event:done");
        recommendation(null, "默认城市", "白茶");
    }

    @Test
    void simulatedProviderTimeoutLeavesNextGuestAnonymous() throws Exception {
        var response = start(true);
        try {
            checkAsyncStart();
        } finally {
            release.countDown();
        }
        assertThat(response.get(10, TimeUnit.SECONDS).body()).contains("event:error", "READ_TIMEOUT");
        recommendation(null, "默认城市", "白茶");
        verifyNoInteractions(forms, logs);
    }

    @Test
    void realClientResetDuringStreamLeavesNextGuestAnonymous() throws Exception {
        holdStream(false, true);
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(8000);
            socket.setSoLinger(true, 0);
            String message = "POST " + STREAM + " HTTP/1.1\r\nHost: 127.0.0.1:" + port
                    + "\r\nAuthorization: " + token(A) + "\r\nContent-Type: application/json\r\n"
                    + "Content-Length: " + BODY.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + BODY;
            socket.getOutputStream().write(message.getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().flush();
            var input = socket.getInputStream();
            var seen = new StringBuilder();
            while (seen.length() < 16384 && seen.indexOf("started") < 0) {
                int next = input.read();
                if (next < 0) break;
                seen.append((char) next);
            }
            assertThat(seen.toString()).contains("event:delta", "started");
            checkAsyncStart();
            // 先关闭 TCP 连接，再允许模拟服务继续向流写入。
        } finally {
            release.countDown();
        }
        assertThat(writeFailed.get(10, TimeUnit.SECONDS)).isTrue();
        recommendation(null, "默认城市", "白茶");
        verifyNoInteractions(forms, logs);
    }
}
