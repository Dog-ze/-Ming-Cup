package com.example.backend.favorite;

import com.example.backend.analytics.model.OperationSource;
import com.example.backend.analytics.region.LocationSource;
import com.example.backend.analytics.region.RegionSnapshot;
import com.example.backend.analytics.service.FavoriteLogService.Context;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import com.example.backend.security.JwtService;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="analytics.favorite.mysql", matches="true")
@SpringBootTest(properties={
        "app.jwt.secret=test-secret-must-contain-at-least-thirty-two-characters",
        "ADMIN_JWT_SECRET=test-admin-secret-must-contain-at-least-thirty-two-characters"
})
class FavoriteAnalyticsMySqlTest {
    @Autowired TeaFavoriteService service;
    @Autowired JdbcTemplate db;
    @Autowired WebApplicationContext web;
    @Autowired JwtService jwt;
    @Autowired com.example.backend.mapper.TeaMapper teaMapper;
    private Long user, other, tea, second;
    private static final RegionSnapshot REGION = new RegionSnapshot("320000", "江苏省", "320500", "苏州市", LocationSource.MANUAL);
    private static final RegionSnapshot OTHER = new RegionSnapshot("320000", "江苏省", "320100", "南京市", LocationSource.MANUAL);

    @BeforeEach void setup() {
        assertTrue(System.getenv("DB_URL").matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/ming_verify([?].*)?"));
        assertEquals("ming_verify", db.queryForObject("SELECT DATABASE()", String.class));
        user = user();
        other = user();
        var teas = db.queryForList("SELECT id FROM tea WHERE enabled=1 ORDER BY id LIMIT 2", Long.class);
        tea = teas.get(0);
        second = teas.get(1);
    }

    private Long user() {
        String name = "fav-" + UUID.randomUUID().toString().substring(0, 16);
        db.update("INSERT INTO user(username,password_hash,analytics_enabled) VALUES(?,'unused',1)", name);
        return db.queryForObject("SELECT id FROM user WHERE username=?", Long.class, name);
    }

    @AfterEach void cleanup() {
        for (Long id : new Long[]{user, other}) {
            if (id == null) continue;
            db.update("DELETE FROM tea_favorite_log WHERE user_id=?", id);
            db.update("DELETE FROM user_tea_favorite WHERE user_id=?", id);
            db.update("DELETE FROM tea_recommend_log WHERE user_id=?", id);
            db.update("DELETE FROM user WHERE id=?", id);
        }
    }

    private Long recommendation(Long owner, Long teaId, RegionSnapshot area, int hoursAgo) {
        var now = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).minusHours(hoursAgo).truncatedTo(ChronoUnit.MILLIS);
        db.update("""
                INSERT INTO tea_recommend_log(user_id,tea_id,tea_name_snapshot,category_snapshot,
                  province_code,province_name,city_code,city_name,location_source,recommend_date,
                  algorithm_version,first_recommended_at,last_recommended_at)
                VALUES(?,?,'fixture','green',?,?,?,?,'MANUAL',?,'test',?,?)
                """, owner, teaId, area.provinceCode(), area.provinceName(), area.cityCode(), area.cityName(),
                now.toLocalDate(), now, now);
        return db.queryForObject("SELECT id FROM tea_recommend_log WHERE user_id=? AND tea_id=? AND city_code=? AND recommend_date=?",
                Long.class, owner, teaId, area.cityCode(), now.toLocalDate());
    }

    private int events() {
        return db.queryForObject("SELECT COUNT(*) FROM tea_favorite_log WHERE user_id=?", Integer.class, user);
    }

    private java.util.List<Long> aiCandidates(Long owner, String mode) {
        return teaMapper.selectFavoriteAwareTea(owner, mode, java.util.List.of(tea, second),
                null, null, null, null, null, false).stream()
                .map(com.example.backend.entity.Tea::getId).toList();
    }

    @Test void ordinaryAiPersonalizationRanksOwnFavoritesAndRetainsOtherCandidates() {
        // 此测试要求独立测试库两款茶类别不同、风味不重叠。
        assertNotEquals(db.queryForObject("SELECT category FROM tea WHERE id=?", String.class, tea),
                db.queryForObject("SELECT category FROM tea WHERE id=?", String.class, second));
        service.addFavorite(user, second);
        service.addFavorite(other, tea);
        assertEquals(java.util.List.of(second, tea), personalCandidates(user));
        assertEquals(java.util.List.of(tea, second), personalCandidates(other));
        service.removeFavorite(user, second);
        assertEquals(java.util.List.of(tea, second), personalCandidates(user));
    }

    private java.util.List<Long> personalCandidates(Long owner) {
        return teaMapper.selectAiPersonalizedTea(owner, null, null, null, null, null, false)
                .stream().map(com.example.backend.entity.Tea::getId).toList();
    }

    private java.util.List<Long> continuationCandidates(Long owner, String mode, java.util.List<Long> excluded,
                                                        String category, String strength, boolean boost) {
        return teaMapper.selectAiContinuationTea(owner, mode, excluded, java.util.List.of(tea, second), category, strength,
                boost, null, null, null, null, null, false).stream()
                .map(com.example.backend.entity.Tea::getId).toList();
    }

    @Test void continuationSqlCombinesHistoryCategoryStrengthAndAccountIsolation() {
        String category = db.queryForObject("SELECT category FROM tea WHERE id=?", String.class, second);
        String strength = db.queryForObject("SELECT suitable_strength FROM tea WHERE id=?", String.class, second);
        service.addFavorite(user, tea);
        service.removeFavorite(user, tea);
        service.addFavorite(other, second);
        assertEquals(java.util.List.of(second), continuationCandidates(user, "EXCLUDE_EVER", java.util.List.of(), category, strength, false));
        assertTrue(continuationCandidates(other, "EXCLUDE_EVER", java.util.List.of(), category, strength, false).isEmpty());
        assertTrue(continuationCandidates(user, "EXCLUDE_EVER", java.util.List.of(second), category, strength, false).isEmpty());
        assertEquals(java.util.List.of(second), continuationCandidates(user, "NONE", java.util.List.of(tea), category, strength, true));
        assertTrue(continuationCandidates(user, "NONE", java.util.List.of(tea), category, "浓厚".equals(strength) ? "清淡" : "浓厚", false).isEmpty());
    }

    @Test void continuationSimilarSqlDoesNotReintroducePreviousTea() {
        String category = db.queryForObject("SELECT category FROM tea WHERE id=?", String.class, second);
        String firstCategory = db.queryForObject("SELECT category FROM tea WHERE id=?", String.class, tea);
        try {
            db.update("UPDATE tea SET category=? WHERE id=?", firstCategory, second);
            service.addFavorite(user, tea);
            assertEquals(java.util.List.of(second), continuationCandidates(user, "SIMILAR_NEW", java.util.List.of(), null, null, false));
            assertTrue(continuationCandidates(user, "SIMILAR_NEW", java.util.List.of(second), null, null, false).isEmpty());
            assertEquals(java.util.List.of(tea), continuationCandidates(user, "ONLY_CURRENT", java.util.List.of(second), null, null, false));
        } finally {
            db.update("UPDATE tea SET category=? WHERE id=?", category, second);
        }
    }

    @Test void aiFavoriteFiltersRespectCurrentHistoryAndAccountIsolation() {
        service.addFavorite(user, tea);
        service.addFavorite(other, second);
        assertEquals(java.util.List.of(tea), aiCandidates(user,"ONLY_CURRENT"));
        assertEquals(java.util.List.of(second), aiCandidates(user,"EXCLUDE_EVER"));
        assertEquals(java.util.List.of(tea), aiCandidates(other,"EXCLUDE_EVER"));
        assertEquals(java.util.List.of(tea), teaMapper.findCurrentFavoritesForAi(user).stream()
                .map(com.example.backend.entity.Tea::getId).toList());
        service.removeFavorite(user, tea);
        assertTrue(teaMapper.findCurrentFavoritesForAi(user).isEmpty());
        assertTrue(aiCandidates(user,"ONLY_CURRENT").isEmpty());
        assertEquals(java.util.List.of(second), aiCandidates(user,"EXCLUDE_EVER"));
        assertEquals(java.util.Set.of(tea,second), new java.util.HashSet<>(aiCandidates(user,"EXCLUDE_CURRENT")));
        assertTrue(aiCandidates(user,"SIMILAR_NEW").isEmpty());
        assertTrue(aiCandidates(user,"UNKNOWN").isEmpty());
    }

    @Test void aiSimilarCandidatesUseRealCategoryOrFlavorAndExcludeCurrent() {
        // 独立测试库，两款测试茶均为启用状态。设置同类后运行真实 MySQL 相似查询。
        String category = db.queryForObject("SELECT category FROM tea WHERE id=?", String.class, second);
        String firstCategory = db.queryForObject("SELECT category FROM tea WHERE id=?", String.class, tea);
        try {
            db.update("UPDATE tea SET category=? WHERE id=?", firstCategory, second);
            service.addFavorite(user, tea);
            assertEquals(java.util.List.of(second), aiCandidates(user,"SIMILAR_NEW"));
        } finally {
            db.update("UPDATE tea SET category=? WHERE id=?", category, second);
        }
    }

    @Test void transitionsAndAttribution() {
        Long rec = recommendation(user, tea, REGION, 0);
        var ctx = new Context(REGION, OperationSource.HOME, rec);
        assertTrue(service.addFavorite(user, tea, ctx));
        assertTrue(service.addFavorite(user, tea, ctx));
        assertEquals(1, events());
        assertEquals(rec, db.queryForObject("SELECT recommend_log_id FROM tea_favorite_log WHERE user_id=?", Long.class, user));
        assertEquals(1, db.queryForObject("""
                SELECT COUNT(*) FROM tea_favorite_log f JOIN tea_recommend_log r ON r.id=f.recommend_log_id
                WHERE f.user_id=? AND f.attributed_at=r.last_recommended_at AND f.action='ADD'
                """, Integer.class, user));
        assertFalse(service.removeFavorite(user, tea, new Context(REGION, OperationSource.FAVORITES, rec)));
        assertFalse(service.removeFavorite(user, tea));
        assertEquals(2, events());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM tea_favorite_log WHERE user_id=? AND action='REMOVE' AND operation_source='FAVORITES' AND recommend_log_id IS NULL", Integer.class,user));
        db.update("UPDATE user SET analytics_enabled=0 WHERE id=?",user);
        assertTrue(service.addFavorite(user,tea,ctx));
        assertEquals(2,events());
        assertEquals(1,service.getFavoriteStatus(user,java.util.List.of(tea)).size());
    }

    @Test void httpAcceptsLegacyAndJsonPutDelete() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(web).build();
        var token = "Bearer " + jwt.createToken(user, "favorite-test");
        var path = "/api/favorites/" + tea;
        Long id = recommendation(user, tea, REGION, 0);
        mvc.perform(put(path).header("Authorization", token).contentType("application/json")
                .content("""
                        {"operationSource":"HOME","recommendLogId":"%s","province":"江苏省","city":"苏州市","locationSource":"MANUAL"}
                        """.formatted(id)))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data").value(true));
        mvc.perform(delete(path).header("Authorization", token).contentType("application/json")
                .content("""
                        {"operationSource":"FAVORITES","province":"江苏省","city":"苏州市","locationSource":"MANUAL"}
                        """))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data").value(false));
        mvc.perform(put(path).header("Authorization", token)).andExpect(jsonPath("$.code").value(0));
        mvc.perform(delete(path).header("Authorization", token)).andExpect(jsonPath("$.code").value(0));
        assertEquals(4, events());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM tea_favorite_log WHERE user_id=? AND recommend_log_id=?", Integer.class,user,id));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM tea_favorite_log WHERE user_id=? AND operation_source='FAVORITES' AND city_code='320500'",Integer.class,user));
    }

    @Test void rejectsForeignWrongTeaWrongRegionExpiredAndUnknownAttribution() {
        var ids = new Long[]{recommendation(other,tea,REGION,0), recommendation(user,second,REGION,0),
                recommendation(user,tea,OTHER,0), recommendation(user,tea,REGION,25)};
        for (Long id : ids) {
            service.addFavorite(user,tea,new Context(REGION,OperationSource.HOME,id));
            service.removeFavorite(user,tea);
        }
        Long good = recommendation(user,tea,REGION,0);
        service.addFavorite(user,tea,new Context(RegionSnapshot.unknown(),OperationSource.HOME,good));
        assertEquals(9,events());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM tea_favorite_log WHERE user_id=? AND recommend_log_id IS NOT NULL",Integer.class,user));
    }

    @Test void concurrentTransitionsAndTransactionalRollback() throws Exception {
        var pool = Executors.newFixedThreadPool(6);
        try {
            var jobs = new java.util.ArrayList<java.util.concurrent.Future<Boolean>>();
            for(int i=0;i<12;i++) jobs.add(pool.submit(()->service.addFavorite(user,tea)));
            for(var job:jobs) assertTrue(job.get(15,TimeUnit.SECONDS));
            assertEquals(1,events());
            jobs.clear();
            for(int i=0;i<12;i++) jobs.add(pool.submit(()->service.removeFavorite(user,tea)));
            for(var job:jobs) assertFalse(job.get(15,TimeUnit.SECONDS));
            assertEquals(2,events());
        } finally { pool.shutdownNow(); }
        // 仅在独立测试库添加临时约束，模拟数据库拒绝本测试用户的历史写入。
        var failing = new Context(REGION, OperationSource.HOME, null);
        db.execute("ALTER TABLE tea_favorite_log ADD CONSTRAINT favorite_test_fail CHECK (user_id <> "
                + user + " OR operation_source <> 'HOME')");
        try {
            assertThrows(RuntimeException.class,()->service.addFavorite(user,tea,failing));
            assertTrue(service.getFavoriteStatus(user,java.util.List.of(tea)).isEmpty());
            assertEquals(2,events());
            assertTrue(service.addFavorite(user,tea));
            assertThrows(RuntimeException.class,()->service.removeFavorite(user,tea,failing));
            assertEquals(java.util.List.of(tea),service.getFavoriteStatus(user,java.util.List.of(tea)));
            assertEquals(3,events());
        } finally { db.execute("ALTER TABLE tea_favorite_log DROP CHECK favorite_test_fail"); }
    }
}
