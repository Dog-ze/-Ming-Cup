package com.example.backend.admin.analytics;

import com.example.backend.admin.auth.AdminJwtService;
import com.example.backend.security.CurrentUser;
import com.example.backend.security.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfSystemProperty(named = "analytics.admin.mysql", matches = "true")
@SpringBootTest(properties = {
        "app.jwt.secret=test-secret-must-contain-at-least-thirty-two-characters",
        "ADMIN_JWT_SECRET=test-admin-secret-must-contain-at-least-thirty-two-characters",
        "AMAP_WEB_SERVICE_KEY=test",
        "app.analytics.min-sample-users=1",
        "DEEPSEEK_BASE_URL=http://127.0.0.1:1",
        "DEEPSEEK_API_KEY=test",
        "DEEPSEEK_CHAT_MODEL=deepseek-chat"
})
class AdminAnalyticsMySqlTest {
    private static final String START = "2026-12-10";
    private static final String END = "2026-12-16";
    private static final String SUZHOU_PROVINCE = "320000";
    private static final String SUZHOU_CITY = "320500";
    private static final String NANJING_CITY = "320100";

    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate db;
    @Autowired AdminJwtService adminJwt;
    @Autowired JwtService userJwt;
    @Autowired AdminAnalyticsService analyticsService;

    private MockMvc mvc;
    private Long adminId;
    private String adminToken;
    private String userToken;
    private Long teaA;
    private Long teaB;
    private String teaAName;
    private String teaBName;
    private final List<Long> users = new ArrayList<>();
    private final List<Long> teas = new ArrayList<>();

    @BeforeEach
    void setUp() {
        String url = System.getenv("DB_URL");
        assertTrue(url != null
                && url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/ming_verify([?].*)?"));
        assertEquals("ming_verify", db.queryForObject("SELECT DATABASE()", String.class));
        mvc = MockMvcBuilders.webAppContextSetup(context).build();

        String adminName = "adm-" + UUID.randomUUID().toString().substring(0, 12);
        db.update("INSERT INTO admin_user(username,password_hash,display_name,status) " +
                "VALUES(?, 'unused', 'Analytics Test', 1)", adminName);
        adminId = db.queryForObject("SELECT id FROM admin_user WHERE username=?", Long.class, adminName);
        adminToken = "Bearer " + adminJwt.createToken(adminId, adminName).token();

        teaAName = "测试龙井-" + UUID.randomUUID().toString().substring(0, 10);
        teaBName = "测试铁观音-" + UUID.randomUUID().toString().substring(0, 10);
        teaA = insertTea(teaAName, "绿茶");
        teaB = insertTea(teaBName, "青茶");

        // 苏州 6 个用户推荐龙井，2 个有效归因收藏；其中 1 个随后取消，另 3 个是自然收藏。
        List<Long> suzhouA = List.of(
                insertUser(), insertUser(), insertUser(), insertUser(), insertUser(), insertUser());
        userToken = "Bearer " + userJwt.createToken(suzhouA.get(0), "analytics-test");
        for (Long user : suzhouA) {
            Long rec = recommend(user, teaA, teaAName, "绿茶",
                    SUZHOU_PROVINCE, "江苏省", SUZHOU_CITY, "苏州市", START);
            if (user.equals(suzhouA.get(0)) || user.equals(suzhouA.get(1))) {
                favorite(user, teaA, teaAName, "绿茶", SUZHOU_PROVINCE, "江苏省",
                        SUZHOU_CITY, "苏州市", START, rec, "ADD");
            }
        }
        favorite(suzhouA.get(0), teaA, teaAName, "绿茶", SUZHOU_PROVINCE, "江苏省",
                SUZHOU_CITY, "苏州市", START, null, "REMOVE");
        for (Long user : suzhouA.subList(2, 5)) {
            favorite(user, teaA, teaAName, "绿茶", SUZHOU_PROVINCE, "江苏省",
                    SUZHOU_CITY, "苏州市", START, null, "ADD");
        }

        // 苏州 5 个用户推荐铁观音，无收藏；用于多茶排行与低样本收藏掩码。
        for (Long user : List.of(insertUser(), insertUser(), insertUser(), insertUser(), insertUser())) {
            recommend(user, teaB, teaBName, "青茶",
                    SUZHOU_PROVINCE, "江苏省", SUZHOU_CITY, "苏州市", "2026-12-11");
        }

        // 南京只有 4 个推荐用户，达到 1 人阈值，地区排行中应展示。
        for (Long user : List.of(insertUser(), insertUser(), insertUser(), insertUser())) {
            recommend(user, teaA, teaAName, "绿茶",
                    SUZHOU_PROVINCE, "江苏省", NANJING_CITY, "南京市", START);
        }
    }

    @AfterEach
    void cleanUp() {
        CurrentUser.clear();
        for (Long user : users) {
            db.update("DELETE FROM tea_favorite_log WHERE user_id=?", user);
            db.update("DELETE FROM tea_recommend_log WHERE user_id=?", user);
            db.update("DELETE FROM user WHERE id=?", user);
        }
        for (Long tea : teas) {
            db.update("DELETE FROM tea WHERE id=?", tea);
        }
        if (adminId != null) {
            db.update("DELETE FROM admin_user WHERE id=?", adminId);
        }
    }

    private Long insertUser() {
        String name = "u-" + UUID.randomUUID().toString().substring(0, 16);
        db.update("INSERT INTO user(username,password_hash,analytics_enabled) VALUES(?, 'unused', 1)", name);
        Long id = db.queryForObject("SELECT id FROM user WHERE username=?", Long.class, name);
        users.add(id);
        return id;
    }

    private Long insertTea(String name, String category) {
        db.update("INSERT INTO tea(name,category,nature,caffeine,flavor_tags,effect_tags," +
                        "suitable_strength,enabled,status) VALUES(?,?,'平','中','[]','[]','适中',1,1)",
                name, category);
        Long id = db.queryForObject("SELECT id FROM tea WHERE name=?", Long.class, name);
        teas.add(id);
        return id;
    }

    private Long recommend(Long user, Long tea, String teaName, String category,
                           String provinceCode, String provinceName,
                           String cityCode, String cityName, String date) {
        LocalDate day = LocalDate.parse(date);
        LocalDateTime at = day.atTime(10, 0);
        db.update("""
                INSERT INTO tea_recommend_log(user_id,tea_id,tea_name_snapshot,category_snapshot,
                  province_code,province_name,city_code,city_name,location_source,recommend_date,
                  algorithm_version,first_recommended_at,last_recommended_at)
                VALUES(?,?,?,?,?,?,?,?,'MANUAL',?,'test',?,?)
                """, user, tea, teaName, category, provinceCode, provinceName, cityCode, cityName,
                day, at, at);
        return db.queryForObject("""
                SELECT id FROM tea_recommend_log
                WHERE user_id=? AND tea_id=? AND city_code=? AND recommend_date=?
                """, Long.class, user, tea, cityCode, day);
    }

    private void favorite(Long user, Long tea, String teaName, String category,
                          String provinceCode, String provinceName,
                          String cityCode, String cityName, String date,
                          Long recommendLogId, String action) {
        String createdAt = date + ("REMOVE".equals(action) ? " 13:00:00" : " 12:00:00");
        LocalDateTime created = LocalDateTime.parse(createdAt.replace(" ", "T"));
        LocalDateTime attributedAt = recommendLogId == null ? null : LocalDate.parse(date).atTime(10, 0);
        db.update("""
                INSERT INTO tea_favorite_log(user_id,tea_id,tea_name_snapshot,category_snapshot,
                  province_code,province_name,city_code,city_name,location_source,`action`,
                  operation_source,recommend_log_id,attributed_at,created_at)
                VALUES(?,?,?,?,?,?,?,?,'MANUAL',?,?,?,?,?)
                """, user, tea, teaName, category, provinceCode, provinceName, cityCode, cityName,
                action, "REMOVE".equals(action) ? "FAVORITES" : "HOME",
                recommendLogId, attributedAt, created);
    }

    private String dateParams(String extra) {
        return "startDate=" + START + "&endDate=" + END + "&" +
                "provinceCode=" + SUZHOU_PROVINCE + "&cityCode=" + SUZHOU_CITY +
                (extra == null ? "" : "&" + extra);
    }

    @Test
    void adminEndpointsRequireAdminToken() throws Exception {
        mvc.perform(get("/api/admin/analytics/overview").param("startDate", START).param("endDate", END))
                .andExpect(jsonPath("$.code").value(40101));
        mvc.perform(get("/api/admin/analytics/overview").header("Authorization", userToken)
                        .param("startDate", START).param("endDate", END))
                .andExpect(jsonPath("$.code").value(40101));
        mvc.perform(get("/api/admin/analytics/overview").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", END))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void overviewRegionsAndRankingsUseDistinctUsersAndThresholds() throws Exception {
        mvc.perform(get("/api/admin/analytics/overview").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", END)
                        .param("provinceCode", SUZHOU_PROVINCE).param("cityCode", SUZHOU_CITY))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.recommendUsers").value(11))
                .andExpect(jsonPath("$.data.recommendCount").value(11))
                .andExpect(jsonPath("$.data.favoriteUsers").value(5))
                .andExpect(jsonPath("$.data.validFavoriteCount").value(5))
                .andExpect(jsonPath("$.data.cancelFavoriteCount").value(1))
                .andExpect(jsonPath("$.data.convertedUsers").value(2))
                .andExpect(jsonPath("$.data.conversionRate").value(18.18))
                .andExpect(jsonPath("$.data.conversionInsufficientSample").value(false));

        mvc.perform(get("/api/admin/analytics/regions").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", END)
                        .param("provinceCode", SUZHOU_PROVINCE))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.list.length()").value(2))
                .andExpect(jsonPath("$.data.list[0].cityCode").value(SUZHOU_CITY))
                .andExpect(jsonPath("$.data.list[0].recommendUsers").value(11))
                .andExpect(jsonPath("$.data.list[0].favoriteUsers").value(5))
                .andExpect(jsonPath("$.data.list[0].topRecommendTeaName").value(teaAName))
                .andExpect(jsonPath("$.data.list[0].topFavoriteTeaName").value(teaAName))
                .andExpect(jsonPath("$.data.list[1].cityCode").value(NANJING_CITY))
                .andExpect(jsonPath("$.data.list[1].recommendUsers").value(4))
                .andExpect(jsonPath("$.data.list[1].topRecommendTeaName").value(teaAName))
                .andExpect(jsonPath("$.data.list[1].favoriteUsers").value(0))
                .andExpect(jsonPath("$.data.list[1].favoriteInsufficientSample").value(false));

        mvc.perform(get("/api/admin/analytics/tea-ranking").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", END)
                        .param("provinceCode", SUZHOU_PROVINCE).param("cityCode", SUZHOU_CITY))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.list[0].teaName").value(teaAName))
                .andExpect(jsonPath("$.data.list[0].recommendUsers").value(6))
                .andExpect(jsonPath("$.data.list[0].favoriteUsers").value(5))
                .andExpect(jsonPath("$.data.list[1].teaName").value(teaBName))
                .andExpect(jsonPath("$.data.list[1].recommendUsers").value(5))
                .andExpect(jsonPath("$.data.list[1].favoriteUsers").value(0))
                .andExpect(jsonPath("$.data.list[1].favoriteInsufficientSample").value(false));

        mvc.perform(get("/api/admin/analytics/category-ranking").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", END)
                        .param("provinceCode", SUZHOU_PROVINCE).param("cityCode", SUZHOU_CITY))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.list[0].category").value("绿茶"))
                .andExpect(jsonPath("$.data.list[0].recommendUsers").value(6))
                .andExpect(jsonPath("$.data.list[0].favoriteUsers").value(5))
                .andExpect(jsonPath("$.data.list[1].category").value("青茶"))
                .andExpect(jsonPath("$.data.list[1].favoriteUsers").value(0))
                .andExpect(jsonPath("$.data.list[1].favoriteInsufficientSample").value(false));
    }

    @Test
    void conversionRateUsesAttributedDistinctUsersAndTrendFillsDates() throws Exception {
        mvc.perform(get("/api/admin/analytics/conversion").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", END)
                        .param("provinceCode", SUZHOU_PROVINCE).param("cityCode", SUZHOU_CITY))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.list[0].teaName").value(teaAName))
                .andExpect(jsonPath("$.data.list[0].recommendUsers").value(6))
                .andExpect(jsonPath("$.data.list[0].convertedUsers").value(2))
                .andExpect(jsonPath("$.data.list[0].conversionRate").value(33.33))
                .andExpect(jsonPath("$.data.list[1].teaName").value(teaBName))
                .andExpect(jsonPath("$.data.list[1].conversionRate").value(0.0));

        mvc.perform(get("/api/admin/analytics/trend").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", END)
                        .param("provinceCode", SUZHOU_PROVINCE).param("cityCode", SUZHOU_CITY))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.points.length()").value(7))
                .andExpect(jsonPath("$.data.points[0].date").value("2026-12-10"))
                .andExpect(jsonPath("$.data.points[0].recommendUsers").value(6))
                .andExpect(jsonPath("$.data.points[0].favoriteUsers").value(5))
                .andExpect(jsonPath("$.data.points[0].convertedUsers").value(2))
                .andExpect(jsonPath("$.data.points[0].conversionRate").value(33.33))
                .andExpect(jsonPath("$.data.points[1].date").value("2026-12-11"))
                .andExpect(jsonPath("$.data.points[1].recommendUsers").value(5))
                .andExpect(jsonPath("$.data.points[1].conversionRate").value(0.0))
                .andExpect(jsonPath("$.data.points[2].recommendUsers").value(0))
                .andExpect(jsonPath("$.data.points[2].conversionInsufficientSample").value(false))
                .andExpect(jsonPath("$.data.points[2].conversionRate").doesNotExist());
    }

    @Test
    void conversionDoesNotMultiplyRecommendationsAndIncludesNextDayAttribution() throws Exception {
        Long first = users.get(0);
        Long existing = db.queryForObject("SELECT id FROM tea_recommend_log WHERE user_id=? AND tea_id=?", Long.class, first, teaA);
        favorite(first, teaA, teaAName, "绿茶", SUZHOU_PROVINCE, "江苏省", SUZHOU_CITY, "苏州市", START, existing, "ADD");
        // 在数据库层模拟错误的跨用户归因，统计层仍必须检查归属。
        favorite(users.get(2), teaA, teaAName, "绿茶", SUZHOU_PROVINCE, "江苏省", SUZHOU_CITY, "苏州市", START, existing, "ADD");
        Long last = insertUser();
        Long rec = recommend(last, teaA, teaAName, "绿茶", SUZHOU_PROVINCE, "江苏省", SUZHOU_CITY, "苏州市", END);
        favorite(last, teaA, teaAName, "绿茶", SUZHOU_PROVINCE, "江苏省", SUZHOU_CITY, "苏州市", END, rec, "ADD");
        db.update("UPDATE tea_favorite_log SET created_at=? WHERE user_id=? AND recommend_log_id=?",
                LocalDate.parse(END).plusDays(1).atTime(8, 0), last, rec);
        mvc.perform(get("/api/admin/analytics/overview").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", END)
                        .param("provinceCode", SUZHOU_PROVINCE).param("cityCode", SUZHOU_CITY))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.recommendCount").value(12))
                .andExpect(jsonPath("$.data.recommendUsers").value(12))
                .andExpect(jsonPath("$.data.convertedUsers").value(3))
                .andExpect(jsonPath("$.data.validFavoriteCount").value(7));
        mvc.perform(get("/api/admin/analytics/trend").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", END)
                        .param("provinceCode", SUZHOU_PROVINCE).param("cityCode", SUZHOU_CITY))
                .andExpect(jsonPath("$.data.points[0].recommendCount").value(6))
                .andExpect(jsonPath("$.data.points[0].convertedUsers").value(2))
                .andExpect(jsonPath("$.data.points[6].convertedUsers").value(1));
        mvc.perform(get("/api/admin/analytics/conversion").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", END)
                        .param("provinceCode", SUZHOU_PROVINCE).param("cityCode", SUZHOU_CITY))
                .andExpect(jsonPath("$.data.list[0].recommendUsers").value(7))
                .andExpect(jsonPath("$.data.list[0].convertedUsers").value(3));
    }

    @Test
    void rankingsUseCoherentLatestSnapshotsWithoutChangingHistoricalCounts() throws Exception {
        db.update("UPDATE tea_recommend_log SET tea_name_snapshot='Z-old', category_snapshot='A-old' WHERE tea_id=?", teaA);
        db.update("UPDATE tea_favorite_log SET tea_name_snapshot='Z-old', category_snapshot='A-old' WHERE tea_id=?", teaA);
        Long user = insertUser();
        recommend(user, teaA, "A-new", "Z-new", SUZHOU_PROVINCE, "江苏省", SUZHOU_CITY, "苏州市", END);
        favorite(user, teaA, "B-favorite", "B-category", SUZHOU_PROVINCE, "江苏省", SUZHOU_CITY, "苏州市", END, null, "ADD");
        mvc.perform(get("/api/admin/analytics/tea-ranking").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", END)
                        .param("provinceCode", SUZHOU_PROVINCE).param("cityCode", SUZHOU_CITY))
                .andExpect(jsonPath("$.data.list[0].teaName").value("B-favorite"))
                .andExpect(jsonPath("$.data.list[0].category").value("B-category"))
                .andExpect(jsonPath("$.data.list[0].recommendUsers").value(7))
                .andExpect(jsonPath("$.data.list[0].favoriteUsers").value(6));
        mvc.perform(get("/api/admin/analytics/conversion").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", END)
                        .param("provinceCode", SUZHOU_PROVINCE).param("cityCode", SUZHOU_CITY))
                .andExpect(jsonPath("$.data.list[0].teaName").value("A-new"))
                .andExpect(jsonPath("$.data.list[0].category").value("Z-new"));
        for (String level : List.of("city", "province")) {
            mvc.perform(get("/api/admin/analytics/regions").header("Authorization", adminToken)
                            .param("startDate", START).param("endDate", END)
                            .param("provinceCode", SUZHOU_PROVINCE).param("level", level))
                    .andExpect(jsonPath("$.data.list[0].topRecommendTeaName").value("A-new"))
                    .andExpect(jsonPath("$.data.list[0].topFavoriteTeaName").value("B-favorite"));
        }
        mvc.perform(get("/api/admin/analytics/tea-ranking").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", START)
                        .param("provinceCode", SUZHOU_PROVINCE).param("cityCode", SUZHOU_CITY))
                .andExpect(jsonPath("$.data.list[0].teaName").value("Z-old"))
                .andExpect(jsonPath("$.data.list[0].category").value("A-old"));
    }

    @Test
    void unknownRegionKeepsCountsButDoesNotExposeTopTeas() throws Exception {
        Long user = insertUser();
        LocalDate day = LocalDate.parse(START);
        db.update("""
                INSERT INTO tea_recommend_log(user_id,tea_id,tea_name_snapshot,category_snapshot,recommend_date,
                  algorithm_version,first_recommended_at,last_recommended_at) VALUES(?,?,?,?,?,'test',?,?)
                """, user, teaA, teaAName, "绿茶", day, day.atTime(10, 0), day.atTime(10, 0));
        db.update("""
                INSERT INTO tea_favorite_log(user_id,tea_id,tea_name_snapshot,category_snapshot,`action`,created_at)
                VALUES(?,?,?,?,'ADD',?)
                """, user, teaA, teaAName, "绿茶", day.atTime(12, 0));
        for (String level : List.of("city", "province")) {
            mvc.perform(get("/api/admin/analytics/regions").header("Authorization", adminToken)
                            .param("startDate", START).param("endDate", END)
                            .param("provinceCode", "UNKNOWN").param("level", level))
                    .andExpect(jsonPath("$.data.list[0].provinceCode").value("UNKNOWN"))
                    .andExpect(jsonPath("$.data.list[0].recommendUsers").value(1))
                    .andExpect(jsonPath("$.data.list[0].favoriteUsers").value(1))
                    .andExpect(jsonPath("$.data.list[0].topRecommendTeaName").doesNotExist())
                    .andExpect(jsonPath("$.data.list[0].topFavoriteTeaName").doesNotExist());
        }
        mvc.perform(get("/api/admin/analytics/tea-ranking").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", END))
                .andExpect(jsonPath("$.data.list[0].recommendUsers").value(11));
    }

    @Test
    void productionThresholdMasksMinorityConversionInRealDatabase() throws Exception {
        org.springframework.test.util.ReflectionTestUtils.setField(analyticsService, "minSampleUsers", 5);
        try {
            mvc.perform(get("/api/admin/analytics/overview").header("Authorization", adminToken)
                            .param("startDate", START).param("endDate", END)
                            .param("provinceCode", SUZHOU_PROVINCE).param("cityCode", SUZHOU_CITY))
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data.sampleThreshold").value(5))
                    .andExpect(jsonPath("$.data.recommendUsers").value(11))
                    .andExpect(jsonPath("$.data.conversionInsufficientSample").value(true))
                    .andExpect(jsonPath("$.data.convertedUsers").doesNotExist())
                    .andExpect(jsonPath("$.data.conversionRate").doesNotExist());
            mvc.perform(get("/api/admin/analytics/conversion").header("Authorization", adminToken)
                            .param("startDate", START).param("endDate", END)
                            .param("provinceCode", SUZHOU_PROVINCE).param("cityCode", SUZHOU_CITY))
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data.total").value(0));
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(analyticsService, "minSampleUsers", 1);
        }
    }

    @Test
    void invalidQueriesReturnBusiness400() throws Exception {
        mvc.perform(get("/api/admin/analytics/tea-ranking").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", END).param("sortBy", "badField"))
                .andExpect(jsonPath("$.code").value(400));
        mvc.perform(get("/api/admin/analytics/overview").header("Authorization", adminToken)
                        .param("startDate", "2026-01-01").param("endDate", "2026-04-01"))
                .andExpect(jsonPath("$.code").value(400));
        mvc.perform(get("/api/admin/analytics/overview").header("Authorization", adminToken)
                        .param("startDate", START).param("endDate", END)
                        .param("provinceCode", SUZHOU_PROVINCE).param("cityCode", "110100"))
                .andExpect(jsonPath("$.code").value(400));
        mvc.perform(get("/api/admin/analytics/overview").header("Authorization", adminToken)
                        .param("startDate", "bad-date").param("endDate", END))
                .andExpect(jsonPath("$.code").value(400));
    }
}
