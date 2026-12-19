package com.example.backend.ai;

import com.example.backend.entity.Tea;
import com.example.backend.entity.TeaRecord;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.example.backend.mapper.TeaMapper;
import com.example.backend.mapper.TeaRecordMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "ai.rating.mysql", matches = "true")
@SpringBootTest(properties = {"app.jwt.secret=test-secret-must-contain-at-least-thirty-two-characters",
        "ADMIN_JWT_SECRET=test-admin-secret-must-contain-at-least-thirty-two-characters"})
@Transactional
class AiTeaRatingMySqlTest {
    @Autowired JdbcTemplate db;
    @Autowired TeaMapper teas;
    @Autowired TeaRecordMapper records;

    @Test void scoreChangesBeforeLimitAndNeverCrossesUserOrHardConstraints() {
        assertEquals("ming_verify", db.queryForObject("SELECT DATABASE()", String.class));
        long owner = newUser(), other = newUser();
        String token = UUID.randomUUID().toString().substring(0, 8);
        long low = newTea("rating-low-" + token, "红茶");
        long high = newTea("rating-high-" + token, "红茶");
        long neutral = newTea("rating-neutral-" + token, "绿茶");
        var ids = List.of(low, high, neutral);
        String lowName = name(low), highName = name(high);
        record(owner, lowName, "红茶", 5);
        long latest = record(owner, lowName, "红茶", 1);
        record(owner, highName, "红茶", 5);
        record(other, lowName, "红茶", 5);
        assertEquals(2, records.findLatestRatingsForAi(owner).size());
        assertEquals(List.of(high, neutral, low), ranked(owner, ids, null, List.of()));
        assertEquals(List.of(low, high, neutral), ranked(other, ids, null, List.of()));
        assertEquals(List.of(high), ranked(owner, ids, "红茶", List.of(low)));
        assertTrue(teas.selectAiPersonalizedTea(owner, null, null, null, null, null, false)
                .stream().anyMatch(t -> t.getId().equals(high)));
        assertEquals(List.of(high, neutral, low), teas.selectFavoriteAwareTea(owner, "EXCLUDE_CURRENT", ids,
                null, null, null, null, null, false).stream().map(Tea::getId).toList());
        records.deleteById(latest);
        assertEquals(List.of(low, high, neutral), ranked(owner, ids, null, List.of()));
        records.update(null, new LambdaUpdateWrapper<TeaRecord>().eq(TeaRecord::getUserId, owner)
                .eq(TeaRecord::getTeaName, highName).set(TeaRecord::getRating, 1));
        assertEquals(List.of(low, neutral, high), ranked(owner, ids, null, List.of()));
    }

    private List<Long> ranked(long user, List<Long> ids, String category, List<Long> excluded) {
        return teas.selectAiContinuationTea(user, "NONE", excluded, ids, category, null, false,
                null, null, null, null, null, false).stream().map(Tea::getId).toList();
    }

    private long newUser() {
        String username = "rating-" + UUID.randomUUID().toString().substring(0, 16);
        db.update("INSERT INTO user(username,password_hash,analytics_enabled) VALUES(?,'unused',1)", username);
        return db.queryForObject("SELECT id FROM user WHERE username=?", Long.class, username);
    }

    private long newTea(String name, String category) {
        db.update("""
                INSERT INTO tea(name,category,nature,caffeine,flavor_tags,effect_tags,suitable_strength,source,enabled,status)
                VALUES(?,?,'平','中',JSON_ARRAY('清淡鲜爽'),JSON_ARRAY('随意'),'适中','local',1,1)
                """, name, category);
        return db.queryForObject("SELECT id FROM tea WHERE name=?", Long.class, name);
    }

    private String name(long id) {
        return db.queryForObject("SELECT name FROM tea WHERE id=?", String.class, id);
    }

    private long record(long user, String name, String category, int rating) {
        db.update("INSERT INTO tea_record(user_id,tea_name,category,acquisition_method,rating) VALUES(?,?,?,'其他',?)",
                user, name, category, rating);
        return db.queryForObject("SELECT MAX(id) FROM tea_record WHERE user_id=?", Long.class, user);
    }
}
