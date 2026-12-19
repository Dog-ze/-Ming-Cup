package com.example.backend.migration;

import org.flywaydb.core.api.MigrationVersion;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class MigrationSchemaRequirements {

    private static final String MANIFEST = "db/schema/migration-structure.tsv";
    private static final String STRUCTURE_SQL = """
            SELECT 'table', TABLE_NAME, '-', TABLE_TYPE
            FROM information_schema.TABLES WHERE TABLE_SCHEMA = ?
            UNION ALL
            SELECT 'column', TABLE_NAME, COLUMN_NAME,
                   CONCAT(REGEXP_REPLACE(COLUMN_TYPE, '^(tinyint|smallint|mediumint|int|bigint)[(][0-9]+[)]', '$1'),
                          '|', IS_NULLABLE, '|', COALESCE(COLUMN_DEFAULT, '<null>'), '|', EXTRA,
                          '|', CASE WHEN TABLE_NAME = 'tea_record' AND COLUMN_NAME = 'operation_id' THEN COALESCE(COLLATION_NAME, '') ELSE '' END)
            FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = ?
            UNION ALL
            SELECT 'index', TABLE_NAME, CONCAT(INDEX_NAME, ':', SEQ_IN_INDEX),
                   CONCAT(COALESCE(COLUMN_NAME, '<expression>'), '|', NON_UNIQUE, '|', COALESCE(SUB_PART, ''),
                          '|', COALESCE(COLLATION, ''), '|', IS_VISIBLE, '|', INDEX_TYPE)
            FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = ?
            UNION ALL
            SELECT 'check', tc.TABLE_NAME, tc.CONSTRAINT_NAME,
                   CONCAT(tc.ENFORCED, '|', cc.CHECK_CLAUSE)
            FROM information_schema.TABLE_CONSTRAINTS tc
            JOIN information_schema.CHECK_CONSTRAINTS cc
              ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME
            WHERE tc.TABLE_SCHEMA = ? AND tc.CONSTRAINT_TYPE = 'CHECK'
            UNION ALL
            SELECT 'foreign key', k.TABLE_NAME, CONCAT(k.CONSTRAINT_NAME, ':', k.ORDINAL_POSITION),
                   CONCAT(k.COLUMN_NAME, '|', k.REFERENCED_TABLE_NAME, '|', k.REFERENCED_COLUMN_NAME, '|',
                          IF(k.REFERENCED_TABLE_SCHEMA = k.TABLE_SCHEMA, 'local', 'other'), '|', r.UPDATE_RULE, '|', r.DELETE_RULE)
            FROM information_schema.KEY_COLUMN_USAGE k
            JOIN information_schema.REFERENTIAL_CONSTRAINTS r
              ON r.CONSTRAINT_SCHEMA = k.CONSTRAINT_SCHEMA AND r.CONSTRAINT_NAME = k.CONSTRAINT_NAME AND r.TABLE_NAME = k.TABLE_NAME
            WHERE k.TABLE_SCHEMA = ? AND k.REFERENCED_TABLE_NAME IS NOT NULL
            """;

    private MigrationSchemaRequirements() {
    }

    static String selectedDatabase(JdbcTemplate jdbc) {
        String schema = jdbc.queryForObject("SELECT DATABASE()", String.class);
        if (schema == null || schema.isBlank()) {
            throw new IllegalStateException("业务数据源未选择 MySQL 数据库");
        }
        return schema;
    }

    static boolean hasObjects(JdbcTemplate jdbc, String schema) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM information_schema.TABLES WHERE TABLE_SCHEMA = ?)
                    OR EXISTS(SELECT 1 FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA = ?)
                    OR EXISTS(SELECT 1 FROM information_schema.EVENTS WHERE EVENT_SCHEMA = ?)
                """, Boolean.class, schema, schema, schema));
    }

    static Map<SchemaObject, String> readStructure(JdbcTemplate jdbc, String schema) {
        return jdbc.query(STRUCTURE_SQL, rows -> {
            Map<SchemaObject, String> objects = new LinkedHashMap<>();
            while (rows.next()) {
                objects.put(new SchemaObject(rows.getString(1), rows.getString(2), rows.getString(3)),
                        rows.getString(4));
            }
            return objects;
        }, schema, schema, schema, schema, schema);
    }

    static SchemaObject table(String name) {
        return new SchemaObject("table", name, "-");
    }

    static void verify(Map<SchemaObject, String> actual, MigrationVersion version, boolean rejectLaterObjects) {
        Map<SchemaObject, String> expected = new LinkedHashMap<>();
        Map<SchemaObject, MigrationVersion> later = new LinkedHashMap<>();
        boolean supported = false;
        for (Requirement requirement : readManifest()) {
            int order = requirement.version().compareTo(version);
            if (order <= 0) {
                expected.put(requirement.object(), requirement.definition());
                supported |= order == 0;
            } else {
                later.putIfAbsent(requirement.object(), requirement.version());
            }
        }
        if (!supported) {
            throw new IllegalStateException("缺少 V" + version + " 的数据库结构清单");
        }

        List<String> problems = new ArrayList<>();
        Set<IndexKey> expectedIndexes = new HashSet<>();
        for (SchemaObject object : expected.keySet()) {
            if (object.kind().equals("index")) {
                expectedIndexes.add(object.indexKey());
            }
        }
        expected.forEach((object, definition) -> {
            String found = actual.get(object);
            if (found == null) {
                if (object.kind().equals("table") || actual.containsKey(table(object.table()))) {
                    problems.add("缺少" + object.label());
                }
            } else if (!definition.equals(found)) {
                problems.add(object.label() + " 定义不符");
            }
        });
        for (SchemaObject object : actual.keySet()) {
            if (object.kind().equals("index") && !expected.containsKey(object)
                    && expectedIndexes.contains(object.indexKey())) {
                problems.add(object.label() + " 定义不符，存在多余索引列");
            }
        }
        if (rejectLaterObjects) {
            later.forEach((object, introduced) -> {
                if (!expected.containsKey(object) && actual.containsKey(object)) {
                    problems.add(object.label() + " 属于更高迁移 V" + introduced);
                }
            });
        }
        if (!problems.isEmpty()) {
            var details = problems.stream().distinct().limit(12).toList();
            throw new IllegalStateException("数据库结构与 V" + version + " 不符：" + String.join("，", details));
        }
    }

    private static List<Requirement> readManifest() {
        try {
            String content = new ClassPathResource(MANIFEST).getContentAsString(StandardCharsets.UTF_8);
            return content.lines()
                    .filter(line -> !line.isBlank() && !line.startsWith("#"))
                    .map(line -> {
                        String[] fields = line.split("\t", 5);
                        if (fields.length != 5) {
                            throw new IllegalStateException("数据库结构清单格式有误");
                        }
                        return new Requirement(MigrationVersion.fromVersion(fields[0]),
                                new SchemaObject(fields[1], fields[2], fields[3]), fields[4]);
                    })
                    .toList();
        } catch (IOException exception) {
            throw new IllegalStateException("无法读取数据库结构清单", exception);
        }
    }

    private record IndexKey(String table, String name) {
    }

    record SchemaObject(String kind, String table, String name) {
        private IndexKey indexKey() {
            return new IndexKey(table, name.substring(0, name.lastIndexOf(':')));
        }

        String label() {
            return switch (kind) {
                case "table" -> "表 " + table;
                case "column" -> "字段 " + table + "." + name;
                case "index" -> "索引 " + table + "." + indexKey().name();
                default -> "约束 " + table + "." + name;
            };
        }
    }

    private record Requirement(MigrationVersion version, SchemaObject object, String definition) {
    }
}
