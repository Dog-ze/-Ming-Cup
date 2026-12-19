package com.example.backend.record;

import com.example.backend.common.BizException;
import com.example.backend.point.PointPolicy;
import com.example.backend.point.PointProperties;
import com.example.backend.record.dto.TeaRecordSaveRequest;
import com.example.backend.record.vo.TeaRecordVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 显式开启后连接独立测试库（默认 ming_m07_test），由 Flyway 从空库建表，
 * 验证真实 MySQL 下的创建幂等、并发唯一键裁决、奖励及旧数据兼容。
 *
 * 运行方式：-Dm07.mysql=true，并配置 M07_DB_PASSWORD；
 * 可选 M07_DB_USERNAME（默认 root）、M07_DB_PORT（默认 3306）、M07_DB_NAME。
 */
@EnabledIfSystemProperty(named = "m07.mysql", matches = "true")
@SpringBootTest(properties = {
        "spring.flyway.enabled=true", "spring.flyway.baseline-on-migrate=false",
        "spring.flyway.clean-disabled=true", "spring.sql.init.mode=never",
        "spring.datasource.hikari.maximum-pool-size=24",
        "spring.datasource.hikari.transaction-isolation=TRANSACTION_READ_COMMITTED",
        "app.jwt.secret=m07-test-only-jwt-key-longer-than-thirty-two-bytes",
        "ADMIN_JWT_SECRET=m07-test-only-admin-key-longer-than-thirty-two-bytes",
        "AMAP_WEB_SERVICE_KEY=test",
        "DEEPSEEK_BASE_URL=http://127.0.0.1:1",
        "DEEPSEEK_API_KEY=test",
        "DEEPSEEK_CHAT_MODEL=deepseek-chat"
})
@Timeout(90)
class TeaRecordOperationIdMySqlTest {
    private static final List<String> IMAGES = List.of(
            "/uploads/records/11111111-1111-1111-1111-111111111111.jpg",
            "/uploads/records/22222222-2222-2222-2222-222222222222.png"
    );

    @DynamicPropertySource
    static void localTestDatabase(DynamicPropertyRegistry properties) {
        String port = envOrDefault("M07_DB_PORT", "3306");
        String username = envOrDefault("M07_DB_USERNAME", "root");
        String password = System.getenv("M07_DB_PASSWORD");
        String database = envOrDefault("M07_DB_NAME", "ming_m07_test");
        if (!port.matches("[1-9][0-9]{3,4}") || Integer.parseInt(port) > 65535
                || !database.matches("[A-Za-z0-9_]+")
                || username.isBlank() || password == null || password.isBlank()) {
            throw new IllegalStateException("请配置 M07_DB_PASSWORD，并检查 M07_DB_PORT、M07_DB_USERNAME、M07_DB_NAME");
        }
        String url = "jdbc:mysql://127.0.0.1:" + port + "/" + database
                + "?serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true";
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.username", () -> username);
        properties.add("spring.datasource.password", () -> password);
        properties.add("spring.flyway.url", () -> url);
        properties.add("spring.flyway.user", () -> username);
        properties.add("spring.flyway.password", () -> password);
    }

    private static String envOrDefault(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Autowired
    private TeaRecordService teaRecordService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PointProperties pointProperties;

    private final List<Long> createdUserIds = new ArrayList<>();

    @AfterEach
    void removeCreatedUsers() {
        for (Long userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM user WHERE id = ?", userId);
        }
        createdUserIds.clear();
    }

    @Test
    void migrationAddsNullableOperationIdAndCompositeUniqueIndex() {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '13' AND success = 1", Long.class))
                .isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_nullable FROM information_schema.columns "
                        + "WHERE table_schema = DATABASE() AND table_name = 'tea_record' AND column_name = 'operation_id'",
                String.class)).isEqualTo("YES");
        assertThat(jdbcTemplate.queryForList(
                "SELECT column_name FROM information_schema.statistics "
                        + "WHERE table_schema = DATABASE() AND table_name = 'tea_record' "
                        + "AND index_name = 'uk_tea_record_user_operation' AND non_unique = 0 "
                        + "ORDER BY seq_in_index",
                String.class)).containsExactly("user_id", "operation_id");
    }

    @Test
    void concurrentRetriesWithSameOperationIdCreateOneRecordBindImagesOnceAndRewardOnce() throws Exception {
        long userId = newUser("race");
        String operationId = newOperationId();
        TeaRecordSaveRequest request = request("并发西湖龙井", operationId, IMAGES);
        int workers = 16;
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        List<Future<TeaRecordVO>> futures = new ArrayList<>();
        Set<Long> returnedIds = new HashSet<>();
        try {
            for (int i = 0; i < workers; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(15, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("等待并发提交起点超时");
                    }
                    return teaRecordService.create(userId, request);
                }));
            }
            assertThat(ready.await(15, TimeUnit.SECONDS)).as("所有事务线程已就绪").isTrue();
            start.countDown();
            for (Future<TeaRecordVO> future : futures) {
                TeaRecordVO result = future.get(45, TimeUnit.SECONDS);
                returnedIds.add(result.id());
                assertThat(result.teaName()).isEqualTo("并发西湖龙井");
                assertThat(result.images()).containsExactlyElementsOf(IMAGES);
            }
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(15, TimeUnit.SECONDS)).as("并发测试线程池已结束").isTrue();
        }

        assertThat(returnedIds).hasSize(1);
        long recordId = returnedIds.iterator().next();
        assertThat(recordCount(userId, operationId)).isEqualTo(1L);
        assertThat(imageCount(recordId)).as("重试不追加或重复绑定图片引用").isEqualTo(2);
        assertRewardOnce(userId);
    }

    @Test
    void retryAfterLostResponseReturnsOriginalRecordWithoutNewReward() {
        long userId = newUser("replay");
        String operationId = newOperationId();
        TeaRecordSaveRequest request = request("超时后重试的茶", operationId, IMAGES);

        TeaRecordVO first = teaRecordService.create(userId, request);
        // 模拟客户端没有收到第一次响应：仍在同一次新建操作中，用同一内容和同一 ID 重试。
        TeaRecordVO retried = teaRecordService.create(userId, request);

        assertThat(retried.id()).isEqualTo(first.id());
        assertThat(retried.images()).containsExactlyElementsOf(IMAGES);
        assertThat(recordCount(userId, operationId)).isEqualTo(1L);
        assertThat(imageCount(first.id())).isEqualTo(2);
        assertRewardOnce(userId);
    }

    @Test
    void retryAfterLostResponseAndLaterEditRecognizesOriginalContent() {
        long userId = newUser("edited");
        String operationId = newOperationId();
        TeaRecordSaveRequest original = request("首次提交的龙井", operationId, IMAGES);

        TeaRecordVO first = teaRecordService.create(userId, original);
        // 让重试发生在奖励资格已恢复的一天，避免每日奖励去重掩盖重复发放。
        String yesterdayRewardKey = PointPolicy.dailyKey("tea-record", userId,
                LocalDate.now(ZoneId.of(pointProperties.getTimezone())).minusDays(1));
        assertThat(jdbcTemplate.update("""
                UPDATE user_point_transaction
                SET business_key = ?, created_at = DATE_SUB(created_at, INTERVAL 1 DAY)
                WHERE user_id = ?
                """, yesterdayRewardKey, userId)).isEqualTo(1);
        // 首次事务已提交，客户端丢失响应。另一设备在重试前改了价格、备注和图片。
        TeaRecordSaveRequest edit = new TeaRecordSaveRequest(
                "编辑后的龙井", "绿茶", null, "线上购买", new BigDecimal("18.00"),
                90, 4, "编辑后的备注", List.of(IMAGES.get(1)), null);
        teaRecordService.update(userId, first.id(), edit);

        TeaRecordSaveRequest retry = new TeaRecordSaveRequest(
                " 首次提交的龙井 ", "绿茶", " ", "线上购买", new BigDecimal("12.5"),
                85, 5, " 重试应与首次请求一致 ", IMAGES, operationId);
        TeaRecordVO replayed = teaRecordService.create(userId, retry);

        assertThat(replayed.id()).isEqualTo(first.id());
        assertThat(replayed.teaName()).isEqualTo("编辑后的龙井");
        assertThat(replayed.price()).isEqualByComparingTo("18.00");
        assertThat(replayed.comment()).isEqualTo("编辑后的备注");
        assertThat(replayed.images()).containsExactly(IMAGES.get(1));
        assertThat(recordCount(userId, operationId)).isEqualTo(1L);
        assertThat(imageCount(first.id())).isEqualTo(1);
        assertRewardOnce(userId);

        TeaRecordSaveRequest editedContentWithOriginalId = new TeaRecordSaveRequest(
                edit.teaName(), edit.category(), edit.brand(), edit.acquisitionMethod(), edit.price(),
                edit.brewTemp(), edit.rating(), edit.comment(), edit.images(), operationId);
        assertThatThrownBy(() -> teaRecordService.create(userId, editedContentWithOriginalId))
                .isInstanceOfSatisfying(BizException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(409));
    }

    @Test
    void firstEditFreezesLastKnownContentForAnExistingOperationWithoutFingerprint() {
        long userId = newUser("oldop");
        String operationId = newOperationId();
        TeaRecordSaveRequest original = request("升级前创建的龙井", operationId, IMAGES);
        TeaRecordVO first = teaRecordService.create(userId, original);
        jdbcTemplate.update("UPDATE tea_record SET creation_fingerprint = NULL WHERE id = ?", first.id());

        teaRecordService.update(userId, first.id(), request("升级后第一次编辑", null, List.of()));
        teaRecordService.update(userId, first.id(), request("升级后再次编辑", null, List.of()));

        TeaRecordVO replayed = teaRecordService.create(userId, original);
        assertThat(replayed.id()).isEqualTo(first.id());
        assertThat(replayed.teaName()).isEqualTo("升级后再次编辑");
        assertThat(recordCount(userId, operationId)).isEqualTo(1L);
        assertRewardOnce(userId);
    }

    @Test
    void sameOperationIdWithDifferentContentIsConflictAndDoesNotRewardAgain() {
        long userId = newUser("conflict");
        String operationId = newOperationId();
        TeaRecordVO original = teaRecordService.create(userId, request("原先的龙井", operationId, IMAGES));

        assertThatThrownBy(() -> teaRecordService.create(
                userId, request("被改成碧螺春", operationId, IMAGES)))
                .isInstanceOfSatisfying(BizException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(409);
                    assertThat(exception.getMessage()).contains("内容不同");
                });

        assertThat(recordCount(userId, operationId)).isEqualTo(1L);
        assertThat(teaRecordService.getDetail(userId, original.id()).teaName()).isEqualTo("原先的龙井");
        assertRewardOnce(userId);
    }

    @Test
    void sameOperationIdIsIndependentBetweenUsers() {
        long firstUser = newUser("ua");
        long secondUser = newUser("ub");
        String operationId = newOperationId();
        TeaRecordSaveRequest request = request("同名操作不同用户", operationId, IMAGES);

        TeaRecordVO first = teaRecordService.create(firstUser, request);
        TeaRecordVO second = teaRecordService.create(secondUser, request);

        assertThat(first.id()).isNotEqualTo(second.id());
        assertThat(recordCount(firstUser, operationId)).isEqualTo(1L);
        assertThat(recordCount(secondUser, operationId)).isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tea_record WHERE operation_id = ?", Long.class, operationId))
                .isEqualTo(2L);
        assertRewardOnce(firstUser);
        assertRewardOnce(secondUser);
    }

    @Test
    void sameUserCanCreateTwoSameContentRecordsWithDifferentOperationIds() {
        long userId = newUser("diff");
        String firstOperationId = newOperationId();
        String secondOperationId = newOperationId();
        TeaRecordSaveRequest firstRequest = request("两杯同款茶", firstOperationId, IMAGES);
        TeaRecordSaveRequest secondRequest = request("两杯同款茶", secondOperationId, IMAGES);

        TeaRecordVO first = teaRecordService.create(userId, firstRequest);
        TeaRecordVO second = teaRecordService.create(userId, secondRequest);

        assertThat(first.id()).isNotEqualTo(second.id());
        assertThat(recordCount(userId, firstOperationId)).isEqualTo(1L);
        assertThat(recordCount(userId, secondOperationId)).isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tea_record WHERE user_id = ?", Long.class, userId)).isEqualTo(2L);
        assertThat(imageCount(first.id())).isEqualTo(2);
        assertThat(imageCount(second.id())).isEqualTo(2);
        // 奖励仍遵守“每日首条茶记”业务规则：两条有意记录都创建，但同一天只奖励一次。
        assertRewardOnce(userId);
    }

    @Test
    void legacyRowsWithNullOperationIdRemainReadableAndEditableAndEditsNeverChangeOperationId() {
        long userId = newUser("legacy");
        String legacyImages = "[\"" + IMAGES.get(0) + "\"]";
        jdbcTemplate.update("""
                        INSERT INTO tea_record
                            (user_id, tea_name, category, acquisition_method, price, brew_temp, rating, comment, images)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                userId, "历史老茶", "绿茶", "线上购买", new BigDecimal("8.00"), 80, 4, "迁移前数据", legacyImages);
        long legacyId = jdbcTemplate.queryForObject(
                "SELECT id FROM tea_record WHERE user_id = ? ORDER BY id DESC LIMIT 1", Long.class, userId);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT operation_id FROM tea_record WHERE id = ?", String.class, legacyId)).isNull();

        TeaRecordVO legacyDetail = teaRecordService.getDetail(userId, legacyId);
        assertThat(legacyDetail.teaName()).isEqualTo("历史老茶");
        assertThat(legacyDetail.images()).containsExactly(IMAGES.get(0));

        TeaRecordVO legacyEdited = teaRecordService.update(userId, legacyId,
                request("历史老茶改名", "record_edit_must_not_write_001", IMAGES));
        assertThat(legacyEdited.teaName()).isEqualTo("历史老茶改名");
        assertThat(legacyEdited.images()).containsExactlyElementsOf(IMAGES);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT operation_id FROM tea_record WHERE id = ?", String.class, legacyId)).isNull();

        String originalOperationId = newOperationId();
        TeaRecordVO created = teaRecordService.create(
                userId, request("新建时带上幂等标识", originalOperationId, IMAGES));
        TeaRecordVO edited = teaRecordService.update(userId, created.id(),
                request("编辑不会覆盖幂等标识", "record_edit_must_not_write_002", List.of(IMAGES.get(1))));
        assertThat(edited.teaName()).isEqualTo("编辑不会覆盖幂等标识");
        assertThat(edited.images()).containsExactly(IMAGES.get(1));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT operation_id FROM tea_record WHERE id = ?", String.class, created.id()))
                .isEqualTo(originalOperationId);
    }

    private long newUser(String label) {
        String username = "m07_" + label + "_" + UUID.randomUUID().toString().substring(0, 8);
        jdbcTemplate.update("INSERT INTO user (username, password_hash) VALUES (?, ?)",
                username, "integration-test-only-not-a-password-hash");
        Long userId = jdbcTemplate.queryForObject(
                "SELECT id FROM user WHERE username = ?", Long.class, username);
        assertThat(userId).isNotNull();
        createdUserIds.add(userId);
        return userId;
    }

    private static String newOperationId() {
        return "record_" + UUID.randomUUID().toString().replace("-", "");
    }

    private static TeaRecordSaveRequest request(
            String teaName, String operationId, List<String> images) {
        return new TeaRecordSaveRequest(
                teaName, "绿茶", null, "线上购买", new BigDecimal("12.50"),
                85, 5, "重试应与首次请求一致", images, operationId);
    }

    private long recordCount(long userId, String operationId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tea_record WHERE user_id = ? AND operation_id = ?",
                Long.class, userId, operationId);
        return count == null ? 0 : count;
    }

    private int imageCount(long recordId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT JSON_LENGTH(images) FROM tea_record WHERE id = ?", Integer.class, recordId);
        return count == null ? 0 : count;
    }

    private void assertRewardOnce(long userId) {
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_point_transaction WHERE user_id = ?", Long.class, userId))
                .isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(change_amount), 0) FROM user_point_transaction WHERE user_id = ?",
                Long.class, userId)).isEqualTo((long) pointProperties.getTeaRecordDaily());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT balance FROM user_point_account WHERE user_id = ?", Integer.class, userId))
                .isEqualTo(pointProperties.getTeaRecordDaily());
    }
}
