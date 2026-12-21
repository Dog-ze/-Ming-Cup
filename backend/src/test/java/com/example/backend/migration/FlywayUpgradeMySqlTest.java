package com.example.backend.migration;

import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfSystemProperty(named = "flyway.mysql", matches = "true")
class FlywayUpgradeMySqlTest {

    private static final String DRIVER = "com.mysql.cj.jdbc.Driver";
    private static final String LOCATION = "classpath:db/migration";
    private static final String HISTORY = "flyway_schema_history";

    private JdbcTemplate admin;
    private String schema;
    private DataSource dataSource;
    private JdbcTemplate db;

    @BeforeEach
    void createIsolatedDatabase() {
        String url = System.getenv("L02_TEST_ADMIN_URL");
        String username = System.getenv("L02_TEST_USERNAME");
        String password = System.getenv("L02_TEST_PASSWORD");
        assertThat(url).as("使用没有库名的本机 MySQL 测试实例 JDBC URL")
                .matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/");
        assertThat(username).as("L02_TEST_USERNAME").isNotBlank();

        admin = new JdbcTemplate(new UnpooledDataSource(DRIVER, url, username, password));
        String newSchema = "ming_l02_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE `" + newSchema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        schema = newSchema;
        dataSource = new UnpooledDataSource(DRIVER, url + schema, username, password);
        db = new JdbcTemplate(dataSource);
    }

    @AfterEach
    void dropIsolatedDatabase() {
        if (schema != null) {
            admin.execute("DROP DATABASE `" + schema + "`");
        }
    }

    @Test
    void emptyDatabaseMigratesBeforeSpringRunsSchemaCheck() {
        app(true).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(DatabaseSchemaChecker.class);
            assertThat(successfulVersions()).containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15", "16");
            assertThat(db.queryForObject("""
                    SELECT type FROM flyway_schema_history WHERE version = '1'
                    """, String.class)).isEqualTo("SQL");
        });
    }

    @Test
    void upgradesVersionSevenAndPreservesExistingData() {
        flyway("7").migrate();
        db.update("INSERT INTO `user`(id, username, password_hash) VALUES (1, 'fixture', 'unused')");
        db.update("INSERT INTO user_point_account(user_id, balance) VALUES (1, 25)");
        db.update("""
                INSERT INTO user_point_transaction(user_id, type, change_amount, balance_after, business_key, description)
                VALUES (1, 'DAILY_CLAIM', 25, 25, 'fixture:points', 'fixture')
                """);
        db.update("INSERT INTO user_tea_favorite(user_id, tea_id, status) VALUES (1, 2, 1), (1, 3, 0)");
        var favorites = db.queryForList("SELECT * FROM user_tea_favorite ORDER BY id");
        var points = db.queryForList("SELECT * FROM user_point_transaction ORDER BY id");

        assertThat(flyway("latest").migrate().migrationsExecuted).isEqualTo(9);
        assertThat(db.queryForObject("SELECT username FROM `user` WHERE id = 1", String.class)).isEqualTo("fixture");
        assertThat(db.queryForObject("SELECT balance FROM user_point_account WHERE user_id = 1", Integer.class))
                .isEqualTo(25);
        assertThat(db.queryForList("SELECT * FROM user_point_transaction ORDER BY id")).isEqualTo(points);
        assertThat(db.queryForList("SELECT * FROM user_tea_favorite ORDER BY id")).isEqualTo(favorites);
        assertThat(db.queryForObject("SELECT confirmed_city_code FROM `user` WHERE id = 1", String.class)).isNull();
        assertThat(successfulVersions()).endsWith("8", "9", "10", "11", "12", "13", "14", "15", "16");
        checker().afterPropertiesSet();
    }

    @Test
    void legacyWithoutHistoryRequiresAnExplicitBaseline() {
        prepareLegacyDatabase("1");

        assertThatThrownBy(() -> flyway("latest").migrate()).isInstanceOf(FlywayException.class);
        assertThatThrownBy(() -> checker().afterPropertiesSet()).hasMessageContaining("缺少 Flyway 历史表");

        app(true).withPropertyValues("spring.flyway.baseline-on-migrate=true", "spring.flyway.baseline-version=1")
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(DatabaseSchemaChecker.class));
        assertThat(successfulVersions()).containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15", "16");
        assertThat(db.queryForObject("""
                SELECT type FROM flyway_schema_history WHERE version = '1'
                """, String.class)).isEqualTo("BASELINE");
        assertThat(db.queryForObject("SELECT username FROM `user` WHERE id = 1", String.class)).isEqualTo("legacy");
        checker().afterPropertiesSet();
    }

    @Test
    void unknownBaselineIsRejectedBeforeCreatingHistory() {
        prepareLegacyDatabase("10");

        app(true).withPropertyValues("spring.flyway.baseline-on-migrate=true", "spring.flyway.baseline-version=999")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseMessage("Flyway 基线版本 V999 未包含在发布包的迁移脚本中");
                });

        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM information_schema.TABLES
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'flyway_schema_history'
                """, Integer.class)).isZero();
        assertThat(db.queryForObject("SELECT username FROM `user` WHERE id = 1", String.class)).isEqualTo("legacy");
    }

    @Test
    void previouslyRecordedUnknownBaselinePreventsStartup() {
        prepareLegacyDatabase("10");
        Flyway.configure().dataSource(dataSource).locations(LOCATION)
                .baselineVersion("999").cleanDisabled(true).load().baseline();

        app(false).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasRootCauseMessage("Flyway 基线版本 V999 未包含在发布包的迁移脚本中");
        });
    }

    @Test
    void recordedPackagedBaselineAtLatestVersionIsAccepted() {
        prepareLegacyDatabase("16");

        app(true).withPropertyValues("spring.flyway.baseline-on-migrate=true", "spring.flyway.baseline-version=16")
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(DatabaseSchemaChecker.class));

        assertThat(successfulVersions()).containsExactly("16");
        assertThat(db.queryForObject("""
                SELECT type FROM flyway_schema_history WHERE version = '16'
                """, String.class)).isEqualTo("BASELINE");
    }

    @Test
    void upgradesVersionFourteenWithoutInventingOriginalContentForExistingRecords() {
        flyway("14").migrate();
        db.update("INSERT INTO `user` (id, username, password_hash) VALUES (1, 'record-owner', 'unused')");
        db.update("""
                INSERT INTO tea_record (user_id, tea_name, category, rating, operation_id)
                VALUES (1, '旧茶记', '绿茶', 4, 'existing-operation')
                """);

        assertThat(flyway("latest").migrate().migrationsExecuted).isEqualTo(2);
        checker().afterPropertiesSet();
        assertThat(successfulVersions()).endsWith("14", "15", "16");
        assertThat(db.queryForObject(
                "SELECT tea_name FROM tea_record WHERE operation_id = 'existing-operation'", String.class))
                .isEqualTo("旧茶记");
        assertThat(db.queryForObject(
                "SELECT creation_fingerprint FROM tea_record WHERE operation_id = 'existing-operation'", byte[].class))
                .isNull();
    }

    @Test
    void rerunningMigrationKeepsHistoryAndFeedback() {
        Flyway migration = flyway("latest");
        migration.migrate();
        db.update("INSERT INTO user_tea_recommend_feedback(user_id, tea_id, feedback) VALUES (1, 2, 1)");
        var history = db.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank");

        assertThat(migration.migrate().migrationsExecuted).isZero();
        assertThat(db.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank")).isEqualTo(history);
        assertThat(db.queryForObject("SELECT feedback FROM user_tea_recommend_feedback", Integer.class)).isEqualTo(1);
        app(false).run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(Flyway.class)
                .hasSingleBean(DatabaseSchemaChecker.class));
    }

    @Test
    void missingTablePreventsStartupWhileMigrationsAreDisabled() {
        flyway("latest").migrate();
        db.execute("DROP TABLE user_tea_recommend_feedback");

        app(false).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("缺少表 user_tea_recommend_feedback");
        });
    }

    @Test
    void missingColumnIsReported() {
        flyway("latest").migrate();
        db.execute("ALTER TABLE `user` DROP CHECK chk_user_confirmed_region, DROP COLUMN confirmed_city_code");

        assertThatThrownBy(() -> checker().afterPropertiesSet())
                .hasMessageContaining("缺少字段 user.confirmed_city_code");
    }

    @Test
    void sameIndexNameWithoutUniquenessIsRejected() {
        flyway("latest").migrate();
        db.execute("""
                ALTER TABLE user_tea_recommend_feedback DROP INDEX uk_feedback_user_tea,
                ADD INDEX uk_feedback_user_tea (user_id, tea_id)
                """);

        assertThatThrownBy(() -> checker().afterPropertiesSet())
                .hasMessageContaining("索引 user_tea_recommend_feedback.uk_feedback_user_tea 定义不符");
    }

    @Test
    void olderVersionWithPendingMigrationIsRejected() {
        flyway("9").migrate();

        assertThatThrownBy(() -> checker().afterPropertiesSet())
                .hasMessageContaining("not applied").hasMessageContaining("10");
    }

    @Test
    void releasedMigrationWithDifferentChecksumIsRejected() {
        flyway("latest").migrate();
        db.update("UPDATE flyway_schema_history SET checksum = CASE WHEN checksum = 0 THEN 1 ELSE 0 END WHERE version = '10'");

        assertThatThrownBy(() -> checker().afterPropertiesSet())
                .hasMessageContaining("checksum mismatch").hasMessageContaining("10");
    }

    @Test
    void unknownFutureMigrationIsRejected() {
        flyway("latest").migrate();
        db.update("""
                INSERT INTO flyway_schema_history(installed_rank, version, description, type, script,
                    checksum, installed_by, execution_time, success)
                VALUES (17, '999', 'future', 'SQL', 'V999__future.sql', 1, 'test', 0, 1)
                """);

        assertThatThrownBy(() -> checker().afterPropertiesSet())
                .hasMessageContaining("999");
    }

    private ApplicationContextRunner app(boolean migrate) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(FlywayAutoConfiguration.class))
                .withUserConfiguration(FlywayBaselineGuard.class, DatabaseSchemaChecker.class)
                .withBean(DataSource.class, () -> dataSource)
                .withPropertyValues("spring.flyway.enabled=" + migrate, "app.database-schema-check.enabled=true");
    }

    @Test
    void versionTenCannotBeBaselinedAsVersionFourteen() {
        prepareLegacyDatabase("10");

        app(true).withPropertyValues("spring.flyway.baseline-on-migrate=true", "spring.flyway.baseline-version=14",
                        "app.database-schema-check.enabled=false")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasStackTraceContaining("数据库结构与 V14 不符")
                            .hasStackTraceContaining("缺少表 ai_chat_request");
                });

        assertNoHistoryAndOriginalUser();
    }

    @Test
    void versionTenCanBeBaselinedAtTenAndUpgradedToLatest() {
        prepareLegacyDatabase("10");

        app(true).withPropertyValues("spring.flyway.baseline-on-migrate=true", "spring.flyway.baseline-version=10")
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(DatabaseSchemaChecker.class));

        assertThat(successfulVersions()).containsExactly("10", "11", "12", "13", "14", "15", "16");
        assertThat(db.queryForObject("SELECT username FROM `user` WHERE id = 1", String.class)).isEqualTo("legacy");
    }

    @Test
    void driftedColumnWithSameNamePreventsBaselining() {
        prepareLegacyDatabase("10");
        db.execute("ALTER TABLE user_point_account MODIFY balance BIGINT NOT NULL DEFAULT 0");

        app(true).withPropertyValues("spring.flyway.baseline-on-migrate=true", "spring.flyway.baseline-version=10")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasStackTraceContaining("字段 user_point_account.balance 定义不符");
                });

        assertNoHistoryAndOriginalUser();
    }

    @ParameterizedTest
    @ValueSource(strings = {"user_id, operation_id, id", "operation_id, user_id"})
    void wrongUniqueIndexColumnsPreventBaselining(String indexColumns) {
        prepareLegacyDatabase("14");
        db.execute("""
                ALTER TABLE tea_record DROP INDEX uk_tea_record_user_operation,
                ADD UNIQUE KEY uk_tea_record_user_operation (%s)
                """.formatted(indexColumns));

        app(true).withPropertyValues("spring.flyway.baseline-on-migrate=true", "spring.flyway.baseline-version=14",
                        "app.database-schema-check.enabled=false")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("索引 tea_record.uk_tea_record_user_operation 定义不符");
                });

        assertNoHistoryAndOriginalUser();
    }

    private void assertNoHistoryAndOriginalUser() {
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM information_schema.TABLES
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'flyway_schema_history'
                """, Integer.class)).isZero();
        assertThat(db.queryForObject("SELECT username FROM `user` WHERE id = 1", String.class)).isEqualTo("legacy");
    }

    private void prepareLegacyDatabase(String version) {
        flyway(version).migrate();
        db.execute("DROP TABLE flyway_schema_history");
        db.update("INSERT INTO `user`(id, username, password_hash) VALUES (1, 'legacy', 'unused')");
    }

    private Flyway flyway(String target) {
        return Flyway.configure().dataSource(dataSource).locations(LOCATION)
                .target(target).baselineOnMigrate(false).cleanDisabled(true).load();
    }

    private DatabaseSchemaChecker checker() {
        return new DatabaseSchemaChecker(dataSource, new String[]{LOCATION}, HISTORY);
    }

    private List<String> successfulVersions() {
        return db.queryForList("""
                SELECT version FROM flyway_schema_history
                WHERE success = 1 AND version IS NOT NULL ORDER BY installed_rank
                """, String.class);
    }
}
