package com.example.backend.admin.user;

import com.example.backend.admin.user.vo.AdminUserListItemVO;
import com.example.backend.common.BizException;
import com.example.backend.security.AdminCurrentUser;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 仅在显式启用时连接本机专用测试库。使用现有 Flyway 迁移创建表。 */
@EnabledIfSystemProperty(named = "m04.mysql", matches = "true")
@SpringBootTest(properties = {
        "spring.flyway.enabled=true", "spring.flyway.baseline-on-migrate=false",
        "spring.sql.init.mode=never", "spring.datasource.hikari.maximum-pool-size=5",
        "spring.datasource.hikari.transaction-isolation=TRANSACTION_REPEATABLE_READ",
        "app.jwt.secret=m04-test-only-jwt-key-longer-than-thirty-two-bytes",
        "ADMIN_JWT_SECRET=m04-test-only-admin-key-longer-than-thirty-two-bytes"
})
@Import(AdminUserStatusMySqlTest.SqlProbe.class)
@Timeout(45)
class AdminUserStatusMySqlTest {
    @DynamicPropertySource
    static void localTestDatabase(DynamicPropertyRegistry properties) {
        String port = System.getenv("M04_DB_PORT");
        String password = System.getenv("M04_DB_PASSWORD");
        if (port == null || !port.matches("[1-9][0-9]{3,4}") || Integer.parseInt(port) > 65535
                || "3306".equals(port) || password == null || password.isBlank()) {
            throw new IllegalStateException("请配置独立测试实例的 M04_DB_PORT 和 M04_DB_PASSWORD");
        }
        String url = "jdbc:mysql://127.0.0.1:" + port + "/ming_m04_test?serverTimezone=Asia/Shanghai";
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.username", () -> "m04");
        properties.add("spring.datasource.password", () -> password);
        properties.add("spring.flyway.url", () -> url);
        properties.add("spring.flyway.user", () -> "m04");
        properties.add("spring.flyway.password", () -> password);
    }

    @Autowired AdminUserService service;
    @Autowired JdbcTemplate db;
    @Autowired SqlProbe probe;
    private Long id;
    private final ExecutorService workers = Executors.newFixedThreadPool(2);

    // 在 JDBC 执行前暂停，确保两个事务都读完旧状态，避免用 sleep 猜测执行顺序。
    @Intercepts(@Signature(type = StatementHandler.class, method = "update", args = Statement.class))
    static class SqlProbe implements Interceptor {
        final List<String> sql = new CopyOnWriteArrayList<>();
        final List<Integer> counts = new CopyOnWriteArrayList<>();
        volatile Runnable beforeUpdate;
        volatile boolean rejectLog;

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            StatementHandler handler = (StatementHandler) invocation.getTarget();
            String statement = handler.getBoundSql().getSql().toLowerCase(Locale.ROOT)
                    .replace((char) 96, ' ').replaceAll("\\s+", " ").trim();
            if (rejectLog && statement.startsWith("insert into admin_operation_log ")) {
                throw new IllegalStateException("模拟审计日志写入失败");
            }
            if (!statement.startsWith("update user ")) return invocation.proceed();
            sql.add(statement);
            Runnable gate = beforeUpdate;
            if (gate != null) gate.run();
            Object result = invocation.proceed();
            counts.add((Integer) result);
            return result;
        }

        void reset() {
            beforeUpdate = null;
            rejectLog = false;
            sql.clear();
            counts.clear();
        }
    }

    @BeforeEach
    void createUser() {
        assertThat(db.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("ming_m04_test");
        assertThat(db.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
        probe.reset();
        String username = "m04_" + UUID.randomUUID().toString().substring(0, 16);
        db.update("""
                INSERT INTO user(username,password_hash,avatar,city,longitude,latitude,
                                 confirmed_province_code,confirmed_city_code,status)
                VALUES (?, 'test', 'old.png', '广州', 113.2644, 23.1291, '440000', '440100', 1)
                """, username);
        id = db.queryForObject("SELECT id FROM user WHERE username=?", Long.class, username);
    }

    @AfterEach
    void cleanUp() throws Exception {
        workers.shutdownNow();
        assertThat(workers.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
        probe.reset();
        if (id != null) {
            db.update("DELETE FROM admin_operation_log WHERE module='user' AND target_id=?", id);
            db.update("DELETE FROM user WHERE id=?", id);
        }
    }

    private AdminUserListItemVO change(long admin, int status) {
        AdminCurrentUser.set(admin, Instant.now().plusSeconds(120));
        try {
            return service.updateStatus(id, status);
        } finally {
            AdminCurrentUser.clear();
        }
    }

    private int status() {
        return db.queryForObject("SELECT status FROM user WHERE id=?", Integer.class, id);
    }

    private List<String> actions() {
        return db.queryForList("""
                SELECT action FROM admin_operation_log
                WHERE module='user' AND target_id=? ORDER BY id
                """, String.class, id);
    }

    @Test
    void onlyStatusAppearsInUpdateAndRepeatedRequestCreatesNoLog() {
        assertThat(change(11, 0).status()).isZero();
        assertThat(status()).isZero();
        assertThat(change(12, 0).status()).isZero();
        assertThat(actions()).containsExactly("disable");
        assertThat(change(11, 1).status()).isOne();
        assertThat(status()).isOne();
        assertThat(actions()).containsExactly("disable", "enable");
        assertThat(probe.sql).hasSize(2).allSatisfy(sql -> assertThat(sql.replaceAll("[\\s()]", ""))
                .isEqualTo("updateusersetstatus=?whereid=?andstatus=?"));
        assertThat(probe.counts).containsExactly(1, 1);
        System.out.println("M04 SQL = " + probe.sql.get(0));
    }

    @Test
    void profileEditCommitsBetweenAdminReadAndWrite() throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        probe.beforeUpdate = () -> {
            ready.countDown();
            try {
                if (!release.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("等待资料更新超时");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        };
        Future<AdminUserListItemVO> result = workers.submit(() -> change(11, 0));
        try {
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(db.update("""
                    UPDATE user SET avatar='new.png', city='深圳', longitude=114.0579, latitude=22.5431,
                           confirmed_province_code='440000', confirmed_city_code='440300' WHERE id=?
                    """, id)).isOne();
        } finally {
            release.countDown();
        }
        var view = result.get(15, TimeUnit.SECONDS);
        assertThat(view.status()).isZero();
        assertThat(view.city()).isEqualTo("深圳");
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM user WHERE id=? AND status=0 AND avatar='new.png' AND city='深圳'
                   AND longitude=114.0579 AND latitude=22.5431
                   AND confirmed_province_code='440000' AND confirmed_city_code='440300'
                """, Integer.class, id)).isOne();
        assertThat(actions()).containsExactly("disable");
    }

    @Test
    void twoRealTransactionsDisableOnce() throws Exception {
        CyclicBarrier gate = new CyclicBarrier(2);
        probe.beforeUpdate = () -> {
            try {
                gate.await(12, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            } catch (BrokenBarrierException | TimeoutException e) {
                throw new IllegalStateException(e);
            }
        };
        var a = workers.submit(() -> change(11, 0));
        var b = workers.submit(() -> change(12, 0));
        assertThat(a.get(20, TimeUnit.SECONDS).status()).isZero();
        assertThat(b.get(20, TimeUnit.SECONDS).status()).isZero();
        assertThat(probe.counts).containsExactlyInAnyOrder(0, 1);
        assertThat(status()).isZero();
        assertThat(actions()).containsExactly("disable");
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM admin_operation_log WHERE module='user' AND target_id=?
                    AND admin_id IN (11,12) AND action='disable'
                    AND JSON_EXTRACT(detail,'$.beforeStatus')=1 AND JSON_EXTRACT(detail,'$.afterStatus')=0
                """, Integer.class, id)).isOne();
    }

    @Test
    void logFailureRollsBackStatus() {
        probe.rejectLog = true;
        assertThatThrownBy(() -> change(11, 0)).isInstanceOf(RuntimeException.class)
                .hasRootCauseMessage("模拟审计日志写入失败");
        assertThat(probe.counts).containsExactly(1);
        assertThat(status()).isOne();
        assertThat(actions()).isEmpty();
    }

    @Test
    void invalidStatusAndMissingUserDoNotWriteLogs() {
        assertThatThrownBy(() -> change(11, 2))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(400));
        db.update("DELETE FROM user WHERE id=?", id);
        assertThatThrownBy(() -> change(11, 0))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(404));
        assertThat(actions()).isEmpty();
        assertThat(probe.sql).isEmpty();
    }
}
