package com.example.backend.ai;

import com.example.backend.admin.tea.AdminTeaService;
import com.example.backend.common.BizException;
import com.example.backend.entity.Tea;
import com.example.backend.feedback.TeaRecommendFeedbackService;
import com.example.backend.mapper.TeaMapper;
import com.example.backend.mapper.TeaRecommendFeedbackMapper;
import com.example.backend.security.AdminCurrentUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "ai.feedback.mysql", matches = "true")
@SpringBootTest(properties = {"app.jwt.secret=test-secret-must-contain-at-least-thirty-two-characters",
        "ADMIN_JWT_SECRET=test-admin-secret-must-contain-at-least-thirty-two-characters"})
@Transactional
class AiRecommendFeedbackMySqlTest {
    @Autowired JdbcTemplate db;
    @Autowired TeaMapper teas;
    @Autowired TeaRecommendFeedbackMapper mapper;
    @Autowired TeaRecommendFeedbackService service;
    @Autowired AdminTeaService admin;

    @Test void validatesRealFeedbackCrudIsolationRankingAndDelete() {
        assertEquals("ming_verify", db.queryForObject("SELECT DATABASE()", String.class));
        long owner = newUser(), other = newUser();
        long low = newTea("红茶"), high = newTea("红茶"), neutral = newTea("绿茶");
        var ids = List.of(low, high, neutral);
        assertFalse(mapper.hasFeedback(owner));
        assertEquals(1, service.saveFeedback(owner, high, 1));
        assertEquals(1, service.saveFeedback(owner, high, 1));
        assertEquals(-1, service.saveFeedback(owner, low, -1));
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM user_tea_recommend_feedback WHERE user_id=?", Integer.class, owner));
        assertEquals(1, service.saveFeedback(other, low, 1));
        assertTrue(mapper.hasFeedback(owner));
        assertEquals(1, service.getFeedbackStatus(other, ids).size());
        assertEquals(2, service.getFeedbackStatus(owner, ids).size());
        assertEquals(List.of(low), mapper.findDislikedTeaIds(owner));
        assertTrue(mapper.findDislikedTeaIds(other).isEmpty());
        assertEquals(List.of(high, neutral), ranked(owner, ids, null, List.of()));
        assertEquals(List.of(low, high, neutral), ranked(other, ids, null, List.of()));
        assertEquals(List.of(high), ranked(owner, ids, "红茶", List.of(low)));
        var personalized = teas.selectAiPersonalizedTea(owner, null, null, null, null, null, false);
        assertEquals(high, personalized.get(0).getId());
        assertFalse(personalized.stream().anyMatch(t -> t.getId() == low));
        assertEquals(List.of(high, neutral), teas.selectFavoriteAwareTea(owner, "EXCLUDE_CURRENT", ids,
                null, null, null, null, null, false).stream().map(Tea::getId).toList());
        assertEquals(1, service.saveFeedback(owner, low, 1));
        assertEquals(List.of(low, high, neutral), ranked(owner, ids, null, List.of()));
        assertEquals(-1, service.saveFeedback(owner, low, -1));
        assertEquals(0, service.removeFeedback(owner, low));
        assertEquals(0, service.removeFeedback(owner, low));
        assertEquals(List.of(high, low, neutral), ranked(owner, ids, null, List.of()));
        assertEquals(1, service.getFeedbackStatus(other, ids).size());
        Tea disabled = new Tea();
        disabled.setId(neutral); disabled.setEnabled(0);
        teas.updateById(disabled);
        assertThrows(BizException.class, () -> service.saveFeedback(owner, neutral, 1));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> db.update(
                "INSERT INTO user_tea_recommend_feedback(user_id,tea_id,feedback) VALUES(?,?,0)", owner, neutral));
        AdminCurrentUser.set(1L, Instant.now().plusSeconds(60));
        try { admin.delete(low); } finally { AdminCurrentUser.clear(); }
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM user_tea_recommend_feedback WHERE tea_id=?", Integer.class, low));
        assertNull(teas.selectById(low));
    }

    private List<Long> ranked(long user, List<Long> ids, String category, List<Long> excluded) {
        return teas.selectAiContinuationTea(user, "NONE", excluded, ids, category, null, false,
                null, null, null, null, null, false).stream().map(Tea::getId).toList();
    }

    private long newUser() {
        String username = "feedback-" + UUID.randomUUID().toString().substring(0, 16);
        db.update("INSERT INTO user(username,password_hash,analytics_enabled) VALUES(?,'unused',1)", username);
        return db.queryForObject("SELECT id FROM user WHERE username=?", Long.class, username);
    }

    private long newTea(String category) {
        String name = "feedback-" + UUID.randomUUID().toString().substring(0,16);
        db.update("""
                INSERT INTO tea(name,category,nature,caffeine,flavor_tags,effect_tags,suitable_strength,source,enabled,status)
                VALUES(?,?,'平','中',JSON_ARRAY('清淡鲜爽'),JSON_ARRAY('随意'),'适中','local',1,1)
                """, name, category);
        return db.queryForObject("SELECT id FROM tea WHERE name=?", Long.class, name);
    }
}
