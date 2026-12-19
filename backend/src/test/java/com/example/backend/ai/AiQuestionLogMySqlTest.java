package com.example.backend.ai;

import com.example.backend.entity.AiQuestionLog;
import com.example.backend.mapper.AiQuestionLogMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 显式指定 -Dtea.mysql=true 后，在已有用户的本地库验证映射。测试行随事务回滚。 */
@EnabledIfSystemProperty(named = "tea.mysql", matches = "true")
@SpringBootTest(properties = {
        "app.jwt.secret=test-secret-must-contain-at-least-thirty-two-characters",
        "ADMIN_JWT_SECRET=test-admin-secret-must-contain-at-least-thirty-two-characters"
})
@Transactional
class AiQuestionLogMySqlTest {
    @Autowired AiQuestionLogMapper mapper;
    @Autowired JdbcTemplate jdbc;

    @Test
    void generatedKeyClassificationAndTerminalStateAreProtected() {
        AiQuestionLog row = new AiQuestionLog();
        row.setUserId(jdbc.queryForObject("select min(id) from `user`", Long.class));
        assertThat(row.getUserId()).as("本地集成测试需要一个已有用户").isNotNull();
        row.setRequestId("log-test-" + UUID.randomUUID());
        row.setStatus("PROCESSING");
        row.setRetryCount(0);
        row.setCreatedAt(LocalDateTime.now());
        row.setUpdatedAt(row.getCreatedAt());
        assertThat(mapper.createLog(row)).isOne();
        assertThat(row.getId()).isPositive();
        row.setScope("IN_SCOPE");
        row.setIntent("BREW_GUIDE");
        row.setTeaName("西湖龙井");
        assertThat(mapper.updateProgress(row)).isOne();
        row.setStatus("SUCCESS");
        row.setRetryCount(1);
        row.setDurationMs(2100L);
        assertThat(mapper.updateProgress(row)).isOne();
        row.setStatus("FAILED");
        assertThat(mapper.updateProgress(row)).isZero();
        assertThat(mapper.selectById(row.getId())).extracting("scope", "intent", "teaName", "status", "retryCount", "durationMs")
                .containsExactly("IN_SCOPE", "BREW_GUIDE", "西湖龙井", "SUCCESS", 1, 2100L);
        assertThatThrownBy(() -> mapper.createLog(row)).isInstanceOf(DuplicateKeyException.class);
    }
}
