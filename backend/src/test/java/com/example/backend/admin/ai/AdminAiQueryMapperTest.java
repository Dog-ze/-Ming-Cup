package com.example.backend.admin.ai;

import com.example.backend.admin.ai.mapper.AdminAiQueryMapper;
import com.example.backend.admin.ai.vo.AdminAiLogVO;
import com.example.backend.admin.ai.vo.AdminAiIntentVO;
import com.example.backend.admin.ai.vo.AdminAiTeaRankVO;
import com.example.backend.admin.ai.vo.AdminAiTrendVO;
import com.example.backend.entity.AiQuestionLog;
import com.example.backend.mapper.AiQuestionLogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/** 仅在已应用 V16、具有测试用户的 MySQL 环境开启，测试记录随事务回滚。 */
@EnabledIfSystemProperty(named = "tea.mysql", matches = "true")
@SpringBootTest(properties = {
        "spring.flyway.enabled=false",
        "app.jwt.secret=test-secret-must-contain-at-least-thirty-two-characters",
        "ADMIN_JWT_SECRET=test-admin-secret-must-contain-at-least-thirty-two-characters"
})
@Transactional
class AdminAiQueryMapperTest {
    @Autowired AdminAiQueryMapper queries;
    @Autowired AiQuestionLogMapper writer;
    @Autowired AdminAiService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired org.apache.ibatis.session.SqlSession sqlSession;
    @Autowired WebApplicationContext context;
    private final String tea = "测试茶" + UUID.randomUUID();
    private final LocalDateTime at = LocalDateTime.of(2026, 12, 13, 0, 0);
    private Long userId;

    @BeforeEach
    void existingUser() {
        userId = jdbc.queryForObject("SELECT MIN(id) FROM `user`", Long.class);
        assertThat(userId).as("需要一个已有测试用户").isNotNull();
    }

    @Test
    void combinedFiltersAndDetailReturnIdenticalFields() {
        var row = insert("西湖龙井", at);
        var query = new AdminAiLogQuery(1L, 10L, userId, row.getRequestId(), "龙井", "IN_SCOPE",
                "BREW_GUIDE", "SUCCESS", at.toLocalDate(), at.toLocalDate());
        var page = service.page(query);
        assertThat(page.total()).isOne();
        assertThat(page.list()).containsExactly(new AdminAiLogVO(row.getId(), userId, row.getRequestId(),
                "IN_SCOPE", "BREW_GUIDE", "西湖龙井", "SUCCESS", 1, 2350L, null, null, at, at.plusSeconds(3),
                "ANSWER", "CONNECT_TIMEOUT", 1200L, 500));
        assertThat(service.detail(row.getId())).isEqualTo(page.list().get(0));
    }

    @Test
    void dateRangeIncludesStartAndLastMillisecondButExcludesNextDay() {
        insert(tea, at.minusSeconds(1));
        insert(tea, at);
        insert(tea, at.plusDays(1).minusNanos(1_000_000));
        insert(tea, at.plusDays(1));
        var page = service.page(new AdminAiLogQuery(null, null, userId, null, tea, null, null, null,
                at.toLocalDate(), at.toLocalDate()));
        assertThat(page.total()).isEqualTo(2);
        assertThat(page.list()).extracting(AdminAiLogVO::createdAt)
                .containsExactly(at.plusDays(1).minusNanos(1_000_000), at);
    }

    @Test
    void sameTimestampIsOrderedByDescendingId() {
        var first = insert(tea, at);
        var second = insert(tea, at);
        var filter = filter(null, tea);
        assertThat(queries.count(filter)).isEqualTo(2);
        assertThat(queries.selectPage(filter, 0, 1).get(0).id()).isEqualTo(second.getId());
        assertThat(queries.selectPage(filter, 1, 1).get(0).id()).isEqualTo(first.getId());
    }

    @Test
    void missingRequestHasNoRows() {
        var filter = filter(UUID.randomUUID().toString(), null);
        assertThat(queries.count(filter)).isZero();
        assertThat(queries.selectPage(filter, 0, 10)).isEmpty();
    }

    @Test
    void wildcardCharactersAreLiteral() {
        insert(tea + "%_茶", at);
        insert(tea + "普通茶", at);
        assertThat(queries.count(filter(null, tea + "%_"))).isOne();
    }

    @Test
    void requestIdIsCaseSensitive() {
        var row = insert(tea, at);
        assertThat(queries.count(filter(row.getRequestId().replace("AI-", "ai-"), null))).isZero();
    }

    @Test
    void realWebConfigurationGuardsAdminAiEndpoints() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();
        mvc.perform(get("/api/admin/ai/overview")).andExpect(jsonPath("$.code").value(40101));
        mvc.perform(get("/api/admin/ai/logs")).andExpect(jsonPath("$.code").value(40101));
        mvc.perform(get("/api/admin/ai/logs/1")).andExpect(jsonPath("$.code").value(40101));
        mvc.perform(get("/api/admin/ai/errors")).andExpect(jsonPath("$.code").value(40101));
        mvc.perform(get("/api/admin/ai/errors/summary")).andExpect(jsonPath("$.code").value(40101));
    }

    private AdminAiQueryMapper.Filter filter(String requestId, String name) {
        return new AdminAiQueryMapper.Filter(userId, requestId, name, null, null, null, null, null);
    }

    private AiQuestionLog insert(String name, LocalDateTime time) {
        var row = new AiQuestionLog();
        row.setUserId(userId);
        row.setRequestId("AI-admin-test-" + UUID.randomUUID());
        row.setStatus("PROCESSING");
        row.setRetryCount(0);
        row.setCreatedAt(time);
        row.setUpdatedAt(time);
        assertThat(writer.createLog(row)).isOne();
        assertThat(writer.recordRetry(row.getId(), "ANSWER", "CONNECT_TIMEOUT", 1200L, 500)).isOne();
        row.setScope("IN_SCOPE");
        row.setIntent("BREW_GUIDE");
        row.setTeaName(name);
        row.setStatus("SUCCESS");
        row.setRetryCount(1);
        row.setDurationMs(2350L);
        row.setUpdatedAt(time.plusSeconds(3));
        assertThat(writer.updateProgress(row)).isOne();
        return row;
    }
    @Test
    void errorsUseStrictCutoffAndPreserveOriginalStatus() {
        var now = LocalDateTime.of(2099, 1, 1, 12, 0);
        var start = now.toLocalDate().atStartOfDay();
        for (int age : new int[]{119,120,121}) fixture("PROCESSING", now.minusSeconds(age), null);
        for (String status : new String[]{"SUCCESS","OUT_OF_SCOPE","CLARIFICATION","TEA_NOT_FOUND"}) {
            fixture(status, start, null);
        }
        Long ledger = jdbc.queryForObject("SELECT COUNT(*) FROM user_point_transaction WHERE user_id=?", Long.class, userId);
        fixture("FAILED", now, "ANSWER");
        String refund = fixture("REFUND_FAILED", start, "REFUND");
        var all = new AdminAiQueryMapper.ErrorFilter(userId,null,null,null,null,start,start.plusDays(1),now.minusSeconds(120));
        var rows = queries.selectErrorPage(all,0,10);
        assertThat(queries.countErrors(all)).isEqualTo(3);
        assertThat(rows).extracting("errorType").containsExactly("REFUND_FAILED","FAILED","TIMEOUT_PENDING");
        assertThat(rows.get(2).createdAt()).isEqualTo(now.minusSeconds(121));
        assertThat(service.detail(rows.get(2).id()).status()).isEqualTo("PROCESSING");
        var timeout = new AdminAiQueryMapper.ErrorFilter(userId,null,"TIMEOUT_PENDING",null,null,start,start.plusDays(1),now.minusSeconds(120));
        assertThat(queries.selectErrorPage(timeout,0,10)).containsExactly(rows.get(2));
        assertThat(queries.selectErrorSummary(timeout)).isEqualTo(
                new com.example.backend.admin.ai.vo.AdminAiErrorSummaryVO(3,1,1,1));
        var query = new AdminAiErrorQuery(null,null,userId,refund,"REFUND_FAILED","REFUND","TEST_CODE",null,null);
        assertThat(service.errorPage(query).list()).containsExactly(rows.get(0));
        assertThat(service.errorSummary(query).refundFailedCount()).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_point_transaction WHERE user_id=?", Long.class, userId))
                .isEqualTo(ledger);
        jdbc.update("UPDATE ai_question_log SET status='SUCCESS' WHERE id=?",rows.get(2).id());
        sqlSession.clearCache();
        assertThat(queries.countErrors(timeout)).isZero();
    }

    @Test
    void noMatchesReturnZeroCounts() {
        var query = new AdminAiErrorQuery(null,null,null,UUID.randomUUID().toString(),null,null,null,null,null);
        assertThat(service.errorSummary(query)).isEqualTo(new com.example.backend.admin.ai.vo.AdminAiErrorSummaryVO(0,0,0,0));
        assertThat(service.errorPage(query).list()).isEmpty();
    }

    private String fixture(String status, LocalDateTime time, String stage) {
        String request = "AI-error-test-" + UUID.randomUUID();
        jdbc.update("INSERT INTO ai_question_log(user_id,request_id,status,created_at,updated_at,error_stage,error_code) VALUES(?,?,?,?,?,?,?)",
                userId,request,status,time,time,stage,stage == null ? null : "TEST_CODE");
        return request;
    }

    private void overviewRow(LocalDateTime time, String status, String scope, String intent,
                             String name, Long duration, int retries) {
        jdbc.update("""
                INSERT INTO ai_question_log(user_id, request_id, status, scope, intent, tea_name,
                        duration_ms, retry_count, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, userId, "overview-test-" + UUID.randomUUID(), status, scope, intent, name,
                duration, retries, time, time);
    }

    private AdminAiOverviewQuery emptyDay(LocalDateTime start) {
        var day = start.toLocalDate();
        var query = new AdminAiOverviewQuery(null, day, day);
        var empty = service.overview(query);
        assertThat(empty.totalCount()).isZero();
        assertThat(empty.retryTotal()).isZero();
        assertThat(empty.averageDurationMs()).isNull();
        assertThat(empty.successRate()).isNull();
        assertThat(empty.trend()).containsExactly(new AdminAiTrendVO(day, 0, 0));
        // 后续用 JdbcTemplate 写入样例，不会自动清除当前 MyBatis 会话的空查询结果。
        sqlSession.clearCache();
        return query;
    }

    @Test
    void overviewMatchesEightRowExample() {
        var time = LocalDateTime.of(2098, 6, 15, 12, 0);
        var query = emptyDay(time);
        overviewRow(time, "SUCCESS", "IN_SCOPE", "BREW_GUIDE", "西湖龙井", 100L, 0);
        overviewRow(time, "SUCCESS", "IN_SCOPE", "TEA_INFO", "西湖龙井", 200L, 1);
        overviewRow(time, "OUT_OF_SCOPE", "OUT_OF_SCOPE", null, null, 300L, 0);
        overviewRow(time, "CLARIFICATION", "UNCLEAR", null, null, 400L, 0);
        overviewRow(time, "TEA_NOT_FOUND", "IN_SCOPE", "TEA_INFO", "碧螺春", 500L, 0);
        overviewRow(time, "FAILED", "IN_SCOPE", "BREW_GUIDE", "铁观音", 600L, 2);
        overviewRow(time, "REFUND_FAILED", "IN_SCOPE", "BREW_GUIDE", "西湖龙井", 700L, 0);
        overviewRow(time, "PROCESSING", null, null, null, 9999L, 0);

        var result = service.overview(query);
        assertThat(result.totalCount()).isEqualTo(8);
        assertThat(result.finishedCount()).isEqualTo(7);
        assertThat(result.normalCount()).isEqualTo(5);
        assertThat(result.failureCount()).isEqualTo(2);
        assertThat(result.processingCount()).isOne();
        assertThat(result.successRate()).isEqualByComparingTo("71.43");
        assertThat(result.averageDurationMs()).isEqualByComparingTo("400.00");
        assertThat(result.retryTotal()).isEqualTo(3);
        assertThat(result.trend()).containsExactly(new AdminAiTrendVO(time.toLocalDate(), 8, 2));
        assertThat(result.intentDistribution()).containsExactly(
                new AdminAiIntentVO("BREW_GUIDE", 3), new AdminAiIntentVO("TEA_INFO", 2));
        assertThat(result.teaRanking()).hasSize(3).contains(new AdminAiTeaRankVO("碧螺春", 1));
        assertThat(result.teaRanking().get(0)).isEqualTo(new AdminAiTeaRankVO("西湖龙井", 3));
        assertThat(result.missingTeaRanking()).containsExactly(new AdminAiTeaRankVO("碧螺春", 1));
    }

    @Test
    void overviewLimitsTiesAndExcludesBlankTeaNames() {
        var time = LocalDateTime.of(2098, 7, 18, 10, 0);
        var query = emptyDay(time);
        for (int i = 12; i >= 1; i--) {
            overviewRow(time, "TEA_NOT_FOUND", "IN_SCOPE", "TEA_INFO", "测试茶%02d".formatted(i), 100L, 0);
        }
        overviewRow(time, "TEA_NOT_FOUND", "IN_SCOPE", null, null, null, 0);
        overviewRow(time, "TEA_NOT_FOUND", "IN_SCOPE", "  ", "  ", null, 0);
        var result = service.overview(query);
        assertThat(result.totalCount()).isEqualTo(14);
        assertThat(result.intentDistribution()).containsExactly(new AdminAiIntentVO("TEA_INFO", 12));
        assertThat(result.teaRanking()).hasSize(10);
        for (int i = 0; i < 10; i++) {
            assertThat(result.teaRanking().get(i)).isEqualTo(new AdminAiTeaRankVO("测试茶%02d".formatted(i + 1), 1));
        }
        assertThat(result.missingTeaRanking()).isEqualTo(result.teaRanking());
    }

    @Test
    void overviewIncludesLastMillisecondAndExcludesNextMidnight() {
        var start = LocalDateTime.of(2098, 8, 20, 0, 0);
        var end = start.plusDays(1);
        var query = emptyDay(start);
        overviewRow(start.minusNanos(1_000_000), "SUCCESS", "IN_SCOPE", "GENERAL", "前日", 500L, 0);
        overviewRow(start, "SUCCESS", "IN_SCOPE", "GENERAL", "当天", 100L, 0);
        overviewRow(end.minusNanos(1_000_000), "FAILED", "IN_SCOPE", "GENERAL", "当天", null, 0);
        overviewRow(end, "SUCCESS", "IN_SCOPE", "GENERAL", "次日", 500L, 0);
        var result = service.overview(query);
        assertThat(result.totalCount()).isEqualTo(2);
        assertThat(result.successRate()).isEqualByComparingTo("50");
        assertThat(result.averageDurationMs()).isEqualByComparingTo("100");
        assertThat(result.teaRanking()).containsExactly(new AdminAiTeaRankVO("当天", 2));
    }

    private AdminAiLogQuery drillDown(LocalDateTime time, String teaName, String group, boolean exact, boolean timed) {
        var date = time.toLocalDate();
        return new AdminAiLogQuery(1L, 100L, null, null, teaName, null, null, null, date, date, group, exact, timed);
    }

    @Test
    void groupedLogsAgreeWithOverviewAndPagination() {
        var time = LocalDateTime.of(2098, 9, 10, 12, 0);
        var overviewQuery = emptyDay(time);
        for (String status : new String[]{"SUCCESS", "OUT_OF_SCOPE", "CLARIFICATION", "TEA_NOT_FOUND",
                "FAILED", "REFUND_FAILED", "PROCESSING"}) {
            overviewRow(time, status, null, null, null, null, 0);
        }
        overviewRow(time.plusDays(1), "FAILED", null, null, null, null, 0);
        var overview = service.overview(overviewQuery);
        var normal = service.page(drillDown(time, null, "NORMAL", false, false));
        var failed = service.page(drillDown(time, null, "FAILED_ONLY", false, false));
        var finished = service.page(drillDown(time, null, "FINISHED", false, false));
        assertThat(normal.total()).isEqualTo(4).isEqualTo(overview.normalCount());
        assertThat(failed.total()).isEqualTo(2).isEqualTo(overview.failureCount());
        assertThat(finished.total()).isEqualTo(6).isEqualTo(overview.finishedCount());
        assertThat(normal.list()).extracting(AdminAiLogVO::status)
                .containsExactlyInAnyOrder("SUCCESS", "OUT_OF_SCOPE", "CLARIFICATION", "TEA_NOT_FOUND");
        assertThat(failed.list()).extracting(AdminAiLogVO::status).containsExactlyInAnyOrder("FAILED", "REFUND_FAILED");
        assertThat(finished.list()).hasSize(6).noneMatch(row -> "PROCESSING".equals(row.status()));
        var day = time.toLocalDate();
        var second = service.page(new AdminAiLogQuery(2L, 1L, userId, null, null, null, null, null,
                day, day, "FAILED_ONLY", false, false));
        assertThat(second.total()).isEqualTo(2);
        assertThat(second.list()).containsExactly(failed.list().get(1));
    }

    @Test
    void exactTeaMatchesTrimmedRankingWithoutChangingFuzzySearch() {
        var time = LocalDateTime.of(2098, 9, 11, 12, 0);
        var overviewQuery = emptyDay(time);
        for (String name : new String[]{"龙井", " 龙井 ", "西湖龙井", "钱塘龙井"}) {
            overviewRow(time, "SUCCESS", "IN_SCOPE", "BREW_GUIDE", name, 100L, 0);
        }
        overviewRow(time, "TEA_NOT_FOUND", "IN_SCOPE", "TEA_INFO", "龙井", 200L, 0);
        var overview = service.overview(overviewQuery);
        var fuzzy = service.page(drillDown(time, "龙井", null, false, false));
        var exact = service.page(drillDown(time, "龙井", null, true, false));
        assertThat(fuzzy.total()).isEqualTo(5);
        assertThat(exact.total()).isEqualTo(3);
        assertThat(exact.list()).hasSize(3).allMatch(row -> row.teaName().trim().equals("龙井"));
        assertThat(overview.teaRanking()).contains(new AdminAiTeaRankVO("龙井", exact.total()));
        var day = time.toLocalDate();
        var missing = service.page(new AdminAiLogQuery(null, null, null, null, "龙井", "IN_SCOPE", "TEA_INFO",
                "TEA_NOT_FOUND", day, day, null, true, null));
        assertThat(missing.total()).isOne();
        assertThat(overview.missingTeaRanking()).containsExactly(new AdminAiTeaRankVO("龙井", missing.total()));
    }

    @Test
    void durationSamplesIncludeZeroAndExcludeUnfinishedOrNull() {
        var time = LocalDateTime.of(2098, 9, 12, 12, 0);
        var overviewQuery = emptyDay(time);
        overviewRow(time, "SUCCESS", "IN_SCOPE", "BREW_GUIDE", "龙井", 0L, 0);
        overviewRow(time, "FAILED", "IN_SCOPE", "TEA_INFO", "碧螺春", 400L, 0);
        overviewRow(time, "SUCCESS", "IN_SCOPE", "TEA_INFO", "铁观音", null, 0);
        overviewRow(time, "PROCESSING", null, null, null, 9999L, 0);
        var result = service.page(drillDown(time, null, "FINISHED", false, true));
        assertThat(result.total()).isEqualTo(2);
        assertThat(result.list()).extracting(AdminAiLogVO::durationMs).containsExactlyInAnyOrder(0L, 400L);
        assertThat(service.overview(overviewQuery).averageDurationMs()).isEqualByComparingTo("200.00");
    }

    @Test
    void failedOnlyExcludesTimeoutFromPageAndSummary() {
        var time = LocalDateTime.of(2001, 9, 13, 12, 0);
        var overviewQuery = emptyDay(time);
        var date = time.toLocalDate();
        for (String status : new String[]{"FAILED", "REFUND_FAILED", "PROCESSING"}) {
            overviewRow(time, status, null, null, null, null, 0);
        }
        var all = new AdminAiErrorQuery(1L, 10L, null, null, null, null, null, date, date);
        var failed = new AdminAiErrorQuery(1L, 10L, null, null, null, null, null, date, date, true);
        assertThat(service.errorPage(all).total()).isEqualTo(3);
        assertThat(service.errorSummary(all).timeoutPendingCount()).isOne();
        var page = service.errorPage(failed);
        assertThat(page.total()).isEqualTo(2).isEqualTo(service.overview(overviewQuery).failureCount());
        assertThat(page.list()).extracting("status").containsExactly("REFUND_FAILED", "FAILED");
        var summary = service.errorSummary(failed);
        assertThat(summary.totalCount()).isEqualTo(page.total());
        assertThat(summary.failedCount()).isOne();
        assertThat(summary.refundFailedCount()).isOne();
        assertThat(summary.timeoutPendingCount()).isZero();
    }
}
