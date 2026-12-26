package com.example.backend.analytics.service;

import com.example.backend.recommend.vo.RecommendationVO;
import com.example.backend.recommend.vo.RecommendResponseVO;
import com.example.backend.security.CurrentUser;
import com.example.backend.security.JwtService;
import com.example.backend.weather.WeatherService;
import com.example.backend.weather.vo.WeatherResponse;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 显式启用的独立 MySQL 测试：真实 JWT、接口、事务和唯一键。天气使用固定测试结果。 */
@EnabledIfSystemProperty(named = "analytics.recommend.mysql", matches = "true")
@SpringBootTest(properties = {
        "app.jwt.secret=test-secret-must-contain-at-least-thirty-two-characters",
        "ADMIN_JWT_SECRET=test-admin-secret-must-contain-at-least-thirty-two-characters"
})
class RecommendAnalyticsMySqlTest {
    @Autowired WebApplicationContext context;
    @Autowired JwtService jwt;
    @Autowired JdbcTemplate db;
    @Autowired RecommendAnalyticsService analytics;
    @MockitoBean WeatherService weather;
    private MockMvc mvc;
    private Long user, other;
    private String token, otherToken;

    @BeforeEach void setUp() {
        String url = System.getenv("DB_URL");
        assertTrue(url != null && url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/ming_verify([?].*)?"));
        assertEquals("ming_verify", db.queryForObject("SELECT DATABASE()", String.class));
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        user = createUser();
        other = createUser();
        token = "Bearer " + jwt.createToken(user, "analytics-test");
        otherToken = "Bearer " + jwt.createToken(other, "analytics-other");
        when(weather.getWeather(any(), any(), any())).thenReturn(
                new WeatherResponse("苏州市", BigDecimal.valueOf(120), BigDecimal.valueOf(31),
                        BigDecimal.valueOf(23), 60, "晴", "mild", "live", OffsetDateTime.now()));
        assertTrue(db.queryForObject("SELECT COUNT(*) FROM tea WHERE enabled=1 AND status=1", Integer.class) >= 2);
    }

    private Long createUser() {
        String name = "analytics-" + UUID.randomUUID().toString().substring(0, 12);
        db.update("INSERT INTO user(username,password_hash) VALUES (?, 'unused')", name);
        return db.queryForObject("SELECT id FROM user WHERE username=?", Long.class, name);
    }

    @AfterEach void cleanUp() {
        CurrentUser.clear();
        for (Long id : new Long[]{user, other}) {
            if (id == null) continue;
            db.update("DELETE FROM tea_recommend_log WHERE user_id=?", id);
            db.update("DELETE FROM user WHERE id=?", id);
        }
    }

    private void preference(String auth, boolean enabled) throws Exception {
        mvc.perform(put("/api/user/analytics-preference").header("Authorization", auth)
                        .contentType("application/json").content("{\"enabled\":" + enabled + "}"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.enabled").value(enabled));
    }

    private List<String> recommend(String auth, String province, String city, String source) throws Exception {
        var req = get("/api/recommend").param("province", province).param("city", city)
                .param("locationSource", source);
        if (auth != null) req.header("Authorization", auth);
        String result = mvc.perform(req).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(header().string("Cache-Control", "no-store")).andReturn().getResponse().getContentAsString();
        var cards = JsonMapper.builder().build().readTree(result).path("data").path("recommendations");
        List<String> ids = new ArrayList<>();
        for (var card : cards) {
            var id = card.path("recommendLogId");
            if (id.isString()) ids.add(id.asText());
        }
        return ids;
    }

    private int count(Long id) {
        return db.queryForObject("SELECT COUNT(*) FROM tea_recommend_log WHERE user_id=?", Integer.class, id);
    }

    private JsonNode batch(List<Long> seen) throws Exception {
        String excluded = seen.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        var response = mvc.perform(get("/api/recommend").header("Authorization", token)
                .param("province", "江苏省").param("city", "苏州市").param("locationSource", "MANUAL")
                .param("excludeTeaIds", excluded)).andExpect(jsonPath("$.code").value(0))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JsonMapper.builder().build().readTree(response).path("data");
    }

    @Test
    @Transactional
    void threeBatchesLogOnlyReturnedCardsAndAttributeSecondBatchFavorite() throws Exception {
        preference(token, true);
        // 本测试在 ming_verify 的回滚事务中使用独立的八款茶，不依赖预置茶库大小。
        db.update("UPDATE tea SET enabled=0 WHERE enabled=1");
        for (int i = 0; i < 8; i++) addTea("中");
        var seen = new ArrayList<Long>();
        int total = 0;
        for (int size : List.of(3, 3, 2)) {
            var result = batch(seen);
            assertEquals(size, result.path("recommendations").size());
            assertEquals(size == 3, result.path("hasMore").asBoolean());
            for (var card : result.path("recommendations")) {
                long teaId = card.path("teaId").asLong();
                assertFalse(seen.contains(teaId));
                seen.add(teaId);
                long logId = Long.parseLong(card.path("recommendLogId").asString());
                assertEquals(teaId, db.queryForObject("SELECT tea_id FROM tea_recommend_log WHERE id=? AND user_id=? AND algorithm_version='weather-feedback-v2'",
                        Long.class, logId, user));
                if (++total == 4) {
                    mvc.perform(put("/api/favorites/" + teaId).header("Authorization", token)
                            .contentType("application/json").content("""
                            {"operationSource":"HOME","locationSource":"MANUAL","province":"江苏省","city":"苏州市","recommendLogId":"%d"}
                            """.formatted(logId))).andExpect(jsonPath("$.code").value(0));
                    assertEquals(logId, db.queryForObject("SELECT recommend_log_id FROM tea_favorite_log WHERE user_id=? AND tea_id=?",
                            Long.class, user, teaId));
                }
            }
            assertEquals(total, count(user));
        }
        assertEquals(0, batch(seen).path("recommendations").size());
        assertEquals(3, batch(List.of()).path("recommendations").size());
        assertEquals(8, count(user));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM user_point_transaction WHERE user_id=?", Integer.class, user));
        preference(token, false);
        var before = db.queryForList("SELECT * FROM tea_recommend_log WHERE user_id=? ORDER BY id", user);
        var next = batch(seen.subList(0, 3));
        assertTrue(next.path("hasMore").asBoolean());
        for (var card : next.path("recommendations")) assertFalse(card.path("recommendLogId").isString());
        assertEquals(before, db.queryForList("SELECT * FROM tea_recommend_log WHERE user_id=? ORDER BY id", user));
    }

    private long addTea(String caffeine) {
        String name = "batch-" + UUID.randomUUID();
        db.update("""
                INSERT INTO tea(name,category,nature,caffeine,flavor_tags,effect_tags,suitable_strength)
                VALUES (?, '绿茶', '平', ?, JSON_ARRAY('清淡鲜爽'), JSON_ARRAY('解腻'), '适中')
                """, name, caffeine);
        return db.queryForObject("SELECT id FROM tea WHERE name=?", Long.class, name);
    }

    @Test
    @Transactional
    void emptyCatalogDoesNotLog() throws Exception {
        db.update("UPDATE tea SET enabled=0 WHERE enabled=1");
        preference(token, true);
        var empty = batch(List.of());
        assertEquals(0, empty.path("recommendations").size());
        assertFalse(empty.path("hasMore").asBoolean());
        assertEquals(0, count(user));
    }

    @Test
    @Transactional
    void smallAndDislikedCatalogsRespectQuestionnaireChanges() throws Exception {
        db.update("UPDATE tea SET enabled=0 WHERE enabled=1");
        preference(token, true);
        long strong = addTea("高");
        long mild = addTea("低");
        var small = batch(List.of());
        assertEquals(2, small.path("recommendations").size());
        assertFalse(small.path("hasMore").asBoolean());
        assertEquals(strong, small.path("recommendations").get(0).path("teaId").asLong());
        for (int insomnia : List.of(1, 0)) {
            mvc.perform(post("/api/questionnaire").header("Authorization", token)
                    .contentType("application/json").content("""
                    {"purpose":0,"constitutionType":2,"insomnia":%d,"flavorPreference":0,"strengthPreference":1}
                    """.formatted(insomnia))).andExpect(jsonPath("$.code").value(0));
            var result = batch(List.of());
            assertTrue(result.path("personalized").asBoolean());
            assertEquals(insomnia + 1, result.path("recommendations").size());
            if (insomnia == 0) assertEquals(mild, result.path("recommendations").get(0).path("teaId").asLong());
        }
        for (long id : List.of(strong, mild)) {
            mvc.perform(put("/api/recommend-feedback/" + id).header("Authorization", token)
                    .contentType("application/json").content("{\"feedback\":-1}"))
                    .andExpect(jsonPath("$.code").value(0));
        }
        var disliked = batch(List.of());
        assertEquals(0, disliked.path("recommendations").size());
        assertFalse(disliked.path("hasMore").asBoolean());
        assertEquals(2, count(user));
    }

    @Test void consentRegionDedupAndAccountIsolation() throws Exception {
        mvc.perform(get("/api/user/analytics-preference"))
                .andExpect(jsonPath("$.code").value(40101));
        mvc.perform(get("/api/user/analytics-preference").header("Authorization", token))
                .andExpect(jsonPath("$.data.enabled").value(false));
        assertTrue(recommend(null, "江苏省", "苏州市", "MANUAL").isEmpty());
        assertTrue(recommend(token, "江苏省", "苏州市", "MANUAL").isEmpty());
        assertEquals(0, count(user));
        preference(token, true);
        var first = recommend(token, "江苏省", "苏州市", "MANUAL");
        assertFalse(first.isEmpty());
        assertEquals(first, recommend(token, "江苏省", "苏州市", "MANUAL"));
        assertEquals(first.size(), count(user));
        assertEquals(first.size(), db.queryForObject(
                "SELECT COUNT(*) FROM tea_recommend_log WHERE user_id=? AND city_code='320500' AND location_source='MANUAL'", Integer.class, user));
        assertTrue(recommend(otherToken, "江苏省", "苏州市", "MANUAL").isEmpty());
        assertEquals(0, count(other));
        var unknown = recommend(token, "", "北京市", "UNKNOWN");
        assertEquals(first.size(), unknown.size());
        assertEquals(first.size(), db.queryForObject(
                "SELECT COUNT(*) FROM tea_recommend_log WHERE user_id=? AND city_code='UNKNOWN'", Integer.class, user));
        var anotherCity = recommend(token, "广东省", "广州市", "MANUAL");
        assertEquals(first.size(), anotherCity.size());
        assertEquals(first.size() * 3, count(user));
        var before = db.queryForList("SELECT * FROM tea_recommend_log WHERE user_id=? ORDER BY id", user);
        preference(token, false);
        assertTrue(recommend(token, "江苏省", "苏州市", "MANUAL").isEmpty());
        assertEquals(before, db.queryForList("SELECT * FROM tea_recommend_log WHERE user_id=? ORDER BY id", user));
    }

    @Test void concurrentRefreshReturnsSameRecordIds() throws Exception {
        preference(token, true);
        var executor = Executors.newFixedThreadPool(4);
        try {
            var tasks = new ArrayList<java.util.concurrent.Future<List<String>>>();
            for (int i = 0; i < 8; i++) tasks.add(executor.submit(
                    () -> recommend(token, "江苏省", "苏州市", "MANUAL")));
            var ids = tasks.get(0).get(15, TimeUnit.SECONDS);
            assertFalse(ids.isEmpty());
            for (var task : tasks) assertEquals(ids, task.get(15, TimeUnit.SECONDS));
            assertEquals(ids.size(), count(user));
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(15, TimeUnit.SECONDS));
        }
    }

    @Test void profileRegionRequiresPersistedConfirmationAndCannotBeBorrowed() throws Exception {
        preference(token, true);
        preference(otherToken, true);
        recommend(token,"江苏省","苏州市","CONFIRMED_PROFILE");
        assertTrue(db.queryForObject("SELECT COUNT(*) FROM tea_recommend_log WHERE user_id=? AND city_code='UNKNOWN'", Integer.class, user)>0);
        mvc.perform(put("/api/user/profile").header("Authorization",token)
                .contentType("application/json").content("""
                {"city":"苏州市","province":"江苏省","locationSource":"MANUAL"}
                """)).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.confirmedCityCode").value("320500"));
        recommend(token,"江苏省","苏州市","CONFIRMED_PROFILE");
        assertTrue(db.queryForObject("SELECT COUNT(*) FROM tea_recommend_log WHERE user_id=? AND city_code='320500'", Integer.class,user)>0);
        recommend(otherToken,"江苏省","苏州市","CONFIRMED_PROFILE");
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM tea_recommend_log WHERE user_id=? AND city_code='320500'",Integer.class,other));
        mvc.perform(put("/api/user/profile").header("Authorization",token)
                .contentType("application/json").content("{\"city\":\"南京市\"}"))
                .andExpect(jsonPath("$.code").value(0));
        assertNull(db.queryForObject("SELECT confirmed_city_code FROM user WHERE id=?",String.class,user));
    }

    @Test void failedBatchRollsBackAndReturnsOriginalCards() throws Exception {
        preference(token, true);
        var original = new RecommendResponseVO(null, false, List.of(
                new RecommendationVO(1L, "茶", "绿茶", null, 1, "理由"),
                new RecommendationVO(2L, "茶", null, null, 1, "理由")));
        CurrentUser.set(user);
        var result = analytics.record(original, "江苏省", "苏州市", "MANUAL", null, null, null);
        assertSame(original, result);
        assertEquals(0, count(user));
    }
}
