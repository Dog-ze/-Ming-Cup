package com.example.backend.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.MigrationVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;

@Component
@Lazy(false)
@ConditionalOnProperty(prefix = "app.database-schema-check", name = "enabled", havingValue = "true")
@DependsOnDatabaseInitialization
public class DatabaseSchemaChecker implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(DatabaseSchemaChecker.class);
    private static final MigrationVersion REQUIRED_VERSION = MigrationVersion.fromVersion("16");

    private final JdbcTemplate jdbc;
    private final Flyway flyway;
    private final String historyTable;

    public DatabaseSchemaChecker(
            DataSource dataSource,
            @Value("${spring.flyway.locations:classpath:db/migration}") String[] locations,
            @Value("${spring.flyway.table:flyway_schema_history}") String historyTable) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.historyTable = historyTable;
        this.flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations(locations)
                .table(historyTable)
                .ignoreMigrationPatterns(new String[0])
                .cleanDisabled(true)
                .load();
    }

    @Override
    public void afterPropertiesSet() {
        String schema = MigrationSchemaRequirements.selectedDatabase(jdbc);
        try {
            var actual = MigrationSchemaRequirements.readStructure(jdbc, schema);
            if (!"BASE TABLE".equals(actual.get(MigrationSchemaRequirements.table(historyTable)))) {
                throw new IllegalStateException("缺少 Flyway 历史表 " + historyTable + "，请按发布清单核对数据库基线");
            }

            flyway.validate();
            var info = flyway.info();
            for (MigrationInfo migration : info.all()) {
                if (migration.getState() == MigrationState.BASELINE) {
                    FlywayBaselineGuard.requirePackagedVersion(migration.getVersion());
                }
            }
            MigrationInfo current = info.current();
            if (current == null || current.getVersion().compareTo(REQUIRED_VERSION) < 0) {
                String version = current == null ? "无" : "V" + current.getVersion();
                throw new IllegalStateException("需要 Flyway 版本 V" + REQUIRED_VERSION + "，当前版本 " + version);
            }

            MigrationSchemaRequirements.verify(actual, REQUIRED_VERSION, false);
            log.info("数据库结构校验通过，库名 {}，Flyway 版本 V{}", schema, current.getVersion());
        } catch (RuntimeException exception) {
            throw new IllegalStateException(
                    "数据库 " + schema + " 校验失败，应用停止启动。详情：" + exception.getMessage(), exception);
        }
    }
}
