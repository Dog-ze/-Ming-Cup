package com.example.backend.questionnaire;

import com.example.backend.point.PointProperties;
import com.example.backend.point.PointService;
import com.example.backend.questionnaire.dto.QuestionnaireSubmitRequest;
import com.example.backend.questionnaire.vo.QuestionnaireVO;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 显式开启后连接独立测试库 ming_m09_test，使用 Flyway 建表并验证真实事务并发。
 * 运行方式：-Dm09.mysql=true，并配置 M09_DB_PORT 与 M09_DB_PASSWORD。
 */
@EnabledIfSystemProperty(named = "m09.mysql", matches = "true")
@SpringBootTest(properties = {
        "spring.flyway.enabled=true", "spring.flyway.baseline-on-migrate=false",
        "spring.flyway.clean-disabled=true", "spring.sql.init.mode=never",
        "spring.datasource.hikari.maximum-pool-size=24",
        "spring.datasource.hikari.transaction-isolation=TRANSACTION_REPEATABLE_READ",
        "app.jwt.secret=m09-test-only-jwt-key-longer-than-thirty-two-bytes",
        "ADMIN_JWT_SECRET=m09-test-only-admin-key-longer-than-thirty-two-bytes",
        "AMAP_WEB_SERVICE_KEY=test",
        "DEEPSEEK_BASE_URL=http://127.0.0.1:1",
        "DEEPSEEK_API_KEY=test",
        "DEEPSEEK_CHAT_MODEL=deepseek-chat"
})
@Import(QuestionnaireConcurrencyMySqlTest.TestStatementProbe.class)
@Timeout(90)
class QuestionnaireConcurrencyMySqlTest {
    private static final int CONCURRENT_REQUESTS = 20;
    private static final String BUSINESS_KEY_PREFIX = "questionnaire-first:";

    @DynamicPropertySource
    static void localTestDatabase(DynamicPropertyRegistry properties) {
        String port = System.getenv("M09_DB_PORT");
        String password = System.getenv("M09_DB_PASSWORD");
        if (port == null || !port.matches("[1-9][0-9]{3,4}") || Integer.parseInt(port) > 65535
                || password == null || password.isBlank()) {
            throw new IllegalStateException("请配置独立测试库的 M09_DB_PORT 和 M09_DB_PASSWORD");
        }
        String url = "jdbc:mysql://127.0.0.1:" + port
                + "/ming_m09_test?serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true";
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.username", () -> "m09");
        properties.add("spring.datasource.password", () -> password);
        properties.add("spring.flyway.url", () -> url);
        properties.add("spring.flyway.user", () -> "m09");
        properties.add("spring.flyway.password", () -> password);
    }

    // 在奖励流水真正写入前注入失败，验证问卷、余额和流水属于同一个事务。
    @Intercepts({
            @Signature(type = StatementHandler.class, method = "query", args = {Statement.class, ResultHandler.class}),
            @Signature(type = StatementHandler.class, method = "update", args = Statement.class)
    })
    static class TestStatementProbe implements Interceptor {
        volatile boolean failRewardWrites;
        final AtomicInteger rejectedWrites = new AtomicInteger();
        volatile String pointLastStatement = "";
        final AtomicInteger questionnairesToPause = new AtomicInteger();
        final ThreadLocal<Boolean> pausePointTransaction = new ThreadLocal<>();
        volatile CountDownLatch questionnaireLocked;
        volatile CountDownLatch releaseQuestionnaire;
        volatile CountDownLatch releasePointTransaction;

        void prepare() {
            questionnaireLocked = new CountDownLatch(1);
            releaseQuestionnaire = new CountDownLatch(1);
            releasePointTransaction = new CountDownLatch(1);
            questionnairesToPause.set(0);
            pausePointTransaction.remove();
        }

        void pauseNextQuestionnaires(int count) {
            questionnaireLocked = new CountDownLatch(count);
            releaseQuestionnaire = new CountDownLatch(1);
            questionnairesToPause.set(count);
        }

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            String statement = normalizedSql((StatementHandler) invocation.getTarget());
            if (Boolean.TRUE.equals(pausePointTransaction.get())) {
                pointLastStatement = statement;
            }
            // 提交事务的第一条 SQL 是 lockUser；让它执行完并在这里停住，用户行锁已持有。
            while (true) {
                int remaining = questionnairesToPause.get();
                if (remaining <= 0) break;
                if (questionnairesToPause.compareAndSet(remaining, remaining - 1)) {
                    Object result = invocation.proceed();
                    questionnaireLocked.countDown();
                    await(releaseQuestionnaire, "等待释放问卷事务");
                    return result;
                }
            }
            if (failRewardWrites && statement.startsWith("insert into user_point_transaction ")) {
                rejectedWrites.incrementAndGet();
                throw new IllegalStateException("模拟首次问卷奖励写入失败");
            }
            if (Boolean.TRUE.equals(pausePointTransaction.get())
                    && statement.startsWith("insert into user_point_transaction ")) {
                pausePointTransaction.remove();
                await(releasePointTransaction, "等待积分操作发起流水写入");
            }
            return invocation.proceed();
        }

        private static void await(CountDownLatch latch, String message) throws InterruptedException {
            if (!latch.await(30, TimeUnit.SECONDS)) throw new IllegalStateException(message + "超时");
        }

        void reset() {
            failRewardWrites = false;
            rejectedWrites.set(0);
            pointLastStatement = "";
        }
    }

    @Autowired QuestionnaireService service;
    @Autowired PointService pointService;
    @Autowired JdbcTemplate db;
    @Autowired TestStatementProbe probe;
    @Autowired PointProperties pointProperties;
    private Long userId;

    @BeforeEach
    void setUp() {
        assertThat(db.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("ming_m09_test");
        assertThat(db.queryForObject("SELECT @@transaction_isolation", String.class))
                .isEqualTo("REPEATABLE-READ");
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM flyway_schema_history
                WHERE success=1 AND version IN ('1', '3')
                """, Integer.class)).isEqualTo(2);
        assertThat(uniqueIndexColumns("questionnaire", "user_id")).containsExactly("user_id");
        assertThat(uniqueIndexColumns("user_point_transaction", "uk_point_transaction_business"))
                .containsExactly("business_key");
        probe.reset();
        probe.prepare();

        userId = createUser();
        assertThat(balance()).isZero();
    }

    private Long createUser() {
        String username = "m09_" + UUID.randomUUID().toString().substring(0, 20);
        db.update("INSERT INTO `user`(username,password_hash) VALUES (?, 'unused')", username);
        Long id = db.queryForObject("SELECT id FROM `user` WHERE username=?", Long.class, username);
        db.update("INSERT INTO user_point_account(user_id,balance) VALUES (?,0)", id);
        return id;
    }

    @Test
    void firstSubmissionAndDailyClaimDoNotDeadlock() throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "m09-cross-operation");
            thread.setDaemon(true);
            return thread;
        });
        Future<QuestionnaireVO> submitted = null;
        Future<Integer> claimed = null;
        try {
            probe.pauseNextQuestionnaires(1);
            submitted = workers.submit(() -> service.submit(userId, request(1)));
            boolean locked = probe.questionnaireLocked.await(15, TimeUnit.SECONDS);
            assertThat(locked).as("首次提交已取得用户锁").isTrue();

            claimed = workers.submit(() -> {
                probe.pausePointTransaction.set(true);
                return pointService.claimDaily(userId);
            });
            long attemptDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!probe.pointLastStatement.startsWith("insert into user_point_account ")
                    && System.nanoTime() < attemptDeadline) {
                Thread.sleep(10);
            }
            assertThat(probe.pointLastStatement).startsWith("insert into user_point_account ");
            assertThat(claimed.isDone()).isFalse();
            // 让每日领取实际进入数据库等待，再释放持有用户锁的提交事务。
            Thread.sleep(300);

            // 释放提交事务和后续流水暂存点后，两者都应正常完成。
            probe.releaseQuestionnaire.countDown();
            probe.releasePointTransaction.countDown();

            QuestionnaireVO result = submitted.get(20, TimeUnit.SECONDS);
            assertMatches(result, request(1));
            assertThat(claimed.get(20, TimeUnit.SECONDS)).isEqualTo(
                    pointProperties.getQuestionnaireFirst() + pointProperties.getDailyClaim());
        } finally {
            if (probe.releasePointTransaction != null) probe.releasePointTransaction.countDown();
            if (probe.releaseQuestionnaire != null) probe.releaseQuestionnaire.countDown();
            if (submitted != null) submitted.cancel(true);
            if (claimed != null) claimed.cancel(true);
            workers.shutdownNow();
            assertThat(workers.awaitTermination(20, TimeUnit.SECONDS))
                    .as("跨业务并发线程及时结束").isTrue();
        }

        String rewardKey = BUSINESS_KEY_PREFIX + userId;
        assertThat(questionnaireCount()).isOne();
        assertThat(rewardCount(rewardKey)).isOne();
        assertThat(transactionCount()).isEqualTo(2);
        assertThat(balance()).isEqualTo(pointProperties.getQuestionnaireFirst() + pointProperties.getDailyClaim());
    }

    @Test
    void differentUsersFirstSubmissionsDoNotDeadlockOnMissingQuestionnaire() throws Exception {
        int userCount = 8;
        ExecutorService workers = Executors.newFixedThreadPool(userCount);
        List<Long> userIds = new ArrayList<>();
        try {
            for (int i = 0; i < userCount; i++) userIds.add(createUser());
            probe.pauseNextQuestionnaires(userCount);
            List<Future<QuestionnaireVO>> results = new ArrayList<>();
            for (int i = 0; i < userCount; i++) {
                Long id = userIds.get(i);
                QuestionnaireSubmitRequest request = request(i);
                results.add(workers.submit(() -> service.submit(id, request)));
            }
            assertThat(probe.questionnaireLocked.await(20, TimeUnit.SECONDS))
                    .as("所有用户都已取得各自用户行锁").isTrue();
            probe.releaseQuestionnaire.countDown();
            for (int i = 0; i < userCount; i++) {
                assertMatches(results.get(i).get(30, TimeUnit.SECONDS), request(i));
            }
            for (Long id : userIds) {
                String rewardKey = BUSINESS_KEY_PREFIX + id;
                assertThat(db.queryForObject("SELECT COUNT(*) FROM questionnaire WHERE user_id=?",
                        Integer.class, id)).isOne();
                assertThat(db.queryForObject("SELECT COUNT(*) FROM user_point_transaction WHERE business_key=?",
                        Integer.class, rewardKey)).isOne();
                assertThat(db.queryForObject("SELECT balance FROM user_point_account WHERE user_id=?",
                        Integer.class, id)).isEqualTo(pointProperties.getQuestionnaireFirst());
            }
        } finally {
            if (probe.releaseQuestionnaire != null) probe.releaseQuestionnaire.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            for (Long id : userIds) deleteUser(id);
        }
    }

    @AfterEach
    void cleanUp() {
        probe.reset();
        if (userId == null) {
            return;
        }
        deleteUser(userId);
    }

    private void deleteUser(Long id) {
        db.update("DELETE FROM user_point_transaction WHERE user_id=?", id);
        db.update("DELETE FROM user_point_account WHERE user_id=?", id);
        db.update("DELETE FROM questionnaire WHERE user_id=?", id);
        db.update("DELETE FROM `user` WHERE id=?", id);
    }

    @Test
    void twentyConcurrentFirstSubmissionsSaveOnceAndRewardOnce() throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(CONCURRENT_REQUESTS);
        CyclicBarrier start = new CyclicBarrier(CONCURRENT_REQUESTS);
        List<QuestionnaireSubmitRequest> requests = new ArrayList<>();
        List<Future<QuestionnaireVO>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < CONCURRENT_REQUESTS; i++) {
                QuestionnaireSubmitRequest request = request(i);
                requests.add(request);
                futures.add(workers.submit(() -> {
                    start.await(20, TimeUnit.SECONDS);
                    return service.submit(userId, request);
                }));
            }
            for (int i = 0; i < futures.size(); i++) {
                QuestionnaireVO result = futures.get(i).get(40, TimeUnit.SECONDS);
                assertMatches(result, requests.get(i));
            }
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(20, TimeUnit.SECONDS))
                    .as("并发提交线程及时结束").isTrue();
        }

        String rewardKey = BUSINESS_KEY_PREFIX + userId;
        int firstReward = pointProperties.getQuestionnaireFirst();
        assertThat(questionnaireCount()).isOne();
        assertThat(rewardCount(rewardKey)).isOne();
        assertThat(transactionCount()).isOne();
        assertThat(rewardStatus(rewardKey)).isEqualTo("SUCCESS");
        assertThat(rewardAmount(rewardKey)).isEqualTo(firstReward);
        assertThat(balance()).isEqualTo(firstReward);

        Long rowId = db.queryForObject("SELECT id FROM questionnaire WHERE user_id=?", Long.class, userId);
        QuestionnaireSubmitRequest edit = new QuestionnaireSubmitRequest(5, 2, 2, 0, 2);
        QuestionnaireVO edited = service.submit(userId, edit);

        assertMatches(edited, edit);
        assertThat(questionnaireCount()).isOne();
        assertThat(db.queryForObject("SELECT id FROM questionnaire WHERE user_id=?", Long.class, userId))
                .isEqualTo(rowId);
        assertThat(savedQuestionnaire()).containsExactly(
                edit.purpose(), edit.constitutionType(), edit.insomnia(),
                edit.flavorPreference(), edit.strengthPreference());
        assertThat(rewardCount(rewardKey)).isOne();
        assertThat(transactionCount()).isOne();
        assertThat(balance()).isEqualTo(firstReward);
    }

    @Test
    void existingQuestionnaireWithoutRewardIsUpdatedWithoutBackfill() {
        QuestionnaireSubmitRequest original = new QuestionnaireSubmitRequest(0, 0, 0, 0, 0);
        db.update("""
                INSERT INTO questionnaire
                    (user_id, purpose, constitution_type, insomnia, flavor_preference, strength_preference)
                VALUES (?, ?, ?, ?, ?, ?)
                """, userId, original.purpose(), original.constitutionType(), original.insomnia(),
                original.flavorPreference(), original.strengthPreference());

        QuestionnaireSubmitRequest edit = new QuestionnaireSubmitRequest(4, 1, 2, 3, 2);
        QuestionnaireVO result = service.submit(userId, edit);

        String rewardKey = BUSINESS_KEY_PREFIX + userId;
        assertMatches(result, edit);
        assertThat(questionnaireCount()).isOne();
        assertThat(savedQuestionnaire()).containsExactly(
                edit.purpose(), edit.constitutionType(), edit.insomnia(),
                edit.flavorPreference(), edit.strengthPreference());
        assertThat(rewardCount(rewardKey)).isZero();
        assertThat(transactionCount()).isZero();
        assertThat(balance()).isZero();
    }

    @Test
    void existingQuestionnaireWithRewardIsUpdatedWithoutAnotherReward() {
        String rewardKey = BUSINESS_KEY_PREFIX + userId;
        int firstReward = pointProperties.getQuestionnaireFirst();
        QuestionnaireSubmitRequest original = new QuestionnaireSubmitRequest(0, 0, 0, 0, 0);
        db.update("""
                INSERT INTO questionnaire
                    (user_id, purpose, constitution_type, insomnia, flavor_preference, strength_preference)
                VALUES (?, ?, ?, ?, ?, ?)
                """, userId, original.purpose(), original.constitutionType(), original.insomnia(),
                original.flavorPreference(), original.strengthPreference());
        db.update("UPDATE user_point_account SET balance=? WHERE user_id=?", firstReward, userId);
        db.update("""
                INSERT INTO user_point_transaction
                    (user_id, type, change_amount, balance_after, business_key, status, description)
                VALUES (?, 'QUESTIONNAIRE_FIRST', ?, ?, ?, 'SUCCESS', '首次完成饮茶问卷奖励')
                """, userId, firstReward, firstReward, rewardKey);

        QuestionnaireSubmitRequest edit = new QuestionnaireSubmitRequest(3, 1, 0, 2, 1);
        QuestionnaireVO result = service.submit(userId, edit);

        assertMatches(result, edit);
        assertThat(questionnaireCount()).isOne();
        assertThat(savedQuestionnaire()).containsExactly(
                edit.purpose(), edit.constitutionType(), edit.insomnia(),
                edit.flavorPreference(), edit.strengthPreference());
        assertThat(rewardCount(rewardKey)).isOne();
        assertThat(transactionCount()).isOne();
        assertThat(balance()).isEqualTo(firstReward);
    }

    @Test
    void rewardWriteFailureRollsBackQuestionnaireAndPointChanges() {
        probe.failRewardWrites = true;

        assertThatThrownBy(() -> service.submit(userId, request(1)))
                .isInstanceOf(RuntimeException.class)
                .hasRootCauseMessage("模拟首次问卷奖励写入失败");

        assertThat(probe.rejectedWrites).hasValue(1);
        assertThat(questionnaireCount()).isZero();
        assertThat(transactionCount()).isZero();
        assertThat(balance()).isZero();
    }

    private List<String> uniqueIndexColumns(String table, String index) {
        return db.queryForList("""
                SELECT COLUMN_NAME FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME=? AND INDEX_NAME=? AND NON_UNIQUE=0
                ORDER BY SEQ_IN_INDEX
                """, String.class, table, index);
    }

    private static String normalizedSql(StatementHandler handler) {
        BoundSql boundSql = handler.getBoundSql();
        return boundSql.getSql().toLowerCase(Locale.ROOT)
                .replace('`', ' ').replaceAll("\\s+", " ").trim();
    }

    private static QuestionnaireSubmitRequest request(int seed) {
        return new QuestionnaireSubmitRequest(seed % 6, seed % 3, (seed + 1) % 3,
                seed % 5, (seed + 2) % 3);
    }

    private static void assertMatches(QuestionnaireVO result, QuestionnaireSubmitRequest request) {
        assertThat(result).isNotNull();
        assertThat(result.purpose()).isEqualTo(request.purpose());
        assertThat(result.constitutionType()).isEqualTo(request.constitutionType());
        assertThat(result.insomnia()).isEqualTo(request.insomnia());
        assertThat(result.flavorPreference()).isEqualTo(request.flavorPreference());
        assertThat(result.strengthPreference()).isEqualTo(request.strengthPreference());
        assertThat(result.updatedAt()).isNotNull();
    }

    private int questionnaireCount() {
        return db.queryForObject("SELECT COUNT(*) FROM questionnaire WHERE user_id=?", Integer.class, userId);
    }

    private List<Integer> savedQuestionnaire() {
        return db.queryForObject("""
                SELECT purpose, constitution_type, insomnia, flavor_preference, strength_preference
                FROM questionnaire WHERE user_id=?
                """, (resultSet, rowNum) -> List.of(
                resultSet.getInt("purpose"),
                resultSet.getInt("constitution_type"),
                resultSet.getInt("insomnia"),
                resultSet.getInt("flavor_preference"),
                resultSet.getInt("strength_preference")
        ), userId);
    }

    private int transactionCount() {
        return db.queryForObject(
                "SELECT COUNT(*) FROM user_point_transaction WHERE user_id=?",
                Integer.class, userId);
    }

    private int rewardCount(String rewardKey) {
        return db.queryForObject("""
                SELECT COUNT(*) FROM user_point_transaction
                WHERE user_id=? AND business_key=? AND type='QUESTIONNAIRE_FIRST'
                  AND change_amount=? AND status='SUCCESS'
                """, Integer.class, userId, rewardKey, pointProperties.getQuestionnaireFirst());
    }

    private String rewardStatus(String rewardKey) {
        return db.queryForObject(
                "SELECT status FROM user_point_transaction WHERE business_key=?",
                String.class, rewardKey);
    }

    private int rewardAmount(String rewardKey) {
        return db.queryForObject(
                "SELECT change_amount FROM user_point_transaction WHERE business_key=?",
                Integer.class, rewardKey);
    }

    private int balance() {
        return db.queryForObject(
                "SELECT balance FROM user_point_account WHERE user_id=?",
                Integer.class, userId);
    }
}
