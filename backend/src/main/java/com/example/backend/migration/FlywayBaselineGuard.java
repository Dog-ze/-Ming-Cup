package com.example.backend.migration;

import org.flywaydb.core.api.MigrationVersion;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.util.regex.Pattern;

@Configuration(proxyBeanMethods = false)
class FlywayBaselineGuard {

    private static final String PACKAGED_SQL = "classpath:db/migration/V*__*.sql";
    private static final Pattern VERSIONED_SQL = Pattern.compile("^V([0-9]+(?:[._][0-9]+)*)__.+\\.sql$");

    @Bean
    FlywayMigrationStrategy guardedFlywayMigration() {
        return flyway -> {
            var configuration = flyway.getConfiguration();
            if (configuration.isBaselineOnMigrate()) {
                MigrationVersion baseline = configuration.getBaselineVersion();
                requirePackagedVersion(baseline);

                JdbcTemplate jdbc = new JdbcTemplate(configuration.getDataSource());
                String[] schemas = configuration.getSchemas();
                String schema = configuration.getDefaultSchema();
                if (schema == null) {
                    schema = schemas.length == 0 ? MigrationSchemaRequirements.selectedDatabase(jdbc) : schemas[0];
                }

                var actual = MigrationSchemaRequirements.readStructure(jdbc, schema);
                if (!actual.containsKey(MigrationSchemaRequirements.table(configuration.getTable()))) {
                    boolean nonEmpty = MigrationSchemaRequirements.hasObjects(jdbc, schema);
                    for (String configured : schemas) {
                        if (!configured.equals(schema) && MigrationSchemaRequirements.hasObjects(jdbc, configured)) {
                            nonEmpty = true;
                        }
                    }
                    if (nonEmpty) {
                        MigrationSchemaRequirements.verify(actual, baseline, true);
                    }
                }
            }
            flyway.migrate();
        };
    }

    static void requirePackagedVersion(MigrationVersion version) {
        try {
            var resolver = new PathMatchingResourcePatternResolver(FlywayBaselineGuard.class.getClassLoader());
            for (var resource : resolver.getResources(PACKAGED_SQL)) {
                String filename = resource.getFilename();
                if (filename == null) {
                    continue;
                }
                var match = VERSIONED_SQL.matcher(filename);
                if (match.matches() && version.equals(MigrationVersion.fromVersion(match.group(1)))) {
                    return;
                }
            }
        } catch (IOException exception) {
            throw new IllegalStateException("无法读取发布包中的 Flyway 迁移脚本", exception);
        }
        throw new IllegalStateException("Flyway 基线版本 V" + version + " 未包含在发布包的迁移脚本中");
    }
}
