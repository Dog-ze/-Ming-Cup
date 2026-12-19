package com.example.backend.analytics;

import com.example.backend.mapper.AnalyticsPreferenceMapper;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;

/** 只允许显式指定本机空测试库 ming_upgrade。不会清空、覆盖或复用已有表。 */
@EnabledIfSystemProperty(named = "analytics.mysql", matches = "true")
class AnalyticsMigrationMySqlTest {
    @Test void upgradeFromV7() throws Exception {
        String url = System.getenv("ANALYTICS_TEST_URL");
        assertTrue(url != null && url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/ming_upgrade"));
        var ds = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url,
                System.getenv("DB_USERNAME"), System.getenv("DB_PASSWORD"));
        var db = new JdbcTemplate(ds);
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()", Integer.class));
        Flyway.configure().dataSource(ds).target("7").load().migrate();
        db.update("INSERT INTO `user`(id,username,password_hash) VALUES(1,'fixture','unused')");
        db.update("INSERT INTO user_tea_favorite(user_id,tea_id,status) VALUES(1,2,1),(1,3,0)");
        var before = db.queryForList("SELECT * FROM user_tea_favorite ORDER BY id");
        var flyway = Flyway.configure().dataSource(ds).target("9").load();
        assertEquals(2, flyway.migrate().migrationsExecuted);
        assertNull(db.queryForObject("SELECT confirmed_city_code FROM user WHERE id=1", String.class));
        assertEquals(0, flyway.migrate().migrationsExecuted);
        assertEquals(before, db.queryForList("SELECT * FROM user_tea_favorite ORDER BY id"));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM tea_favorite_log", Integer.class));
        var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), ds));
        config.addMapper(AnalyticsPreferenceMapper.class);
        try (var session = new SqlSessionFactoryBuilder().build(config).openSession(false)) {
            var mapper = session.getMapper(AnalyticsPreferenceMapper.class);
            assertFalse(mapper.isEnabled(1));
            mapper.setEnabled(1, true);
            assertTrue(mapper.isEnabled(1));
            assertFalse(mapper.isEnabled(2));
            mapper.setEnabled(1, false);
            assertFalse(mapper.isEnabled(1));
            session.rollback();
        }

        String insert = """
            INSERT INTO tea_recommend_log(user_id,tea_id,tea_name_snapshot,category_snapshot,
                province_code,province_name,city_code,city_name,location_source,recommend_date,
                algorithm_version,first_recommended_at,last_recommended_at)
            VALUES(1,2,'茶','绿茶','320000','江苏省',?,?,'MANUAL','2026-12-16','v1',
                '2026-12-16 10:00:00','2026-12-16 10:00:00')
            """;
        db.update(insert, "320500","苏州市");
        assertThrows(org.springframework.dao.DuplicateKeyException.class, () -> db.update(insert,"320500","苏州市"));
        db.update(insert + " ON DUPLICATE KEY UPDATE last_recommended_at='2026-12-16 11:00:00'", "320500","苏州市");
        db.update(insert,"320100","南京市");
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM tea_recommend_log",Integer.class));
        long id = db.queryForObject("SELECT id FROM tea_recommend_log WHERE city_code='320500' AND HOUR(first_recommended_at)=10 AND HOUR(last_recommended_at)=11", Long.class);
        String event = """
            INSERT INTO tea_favorite_log(user_id,tea_id,tea_name_snapshot,category_snapshot,
                province_code,province_name,city_code,city_name,location_source,
                `action`,recommend_log_id,attributed_at,created_at)
            VALUES(1,2,'茶','绿茶','320000','江苏省','320500','苏州市','MANUAL',?,?,?,?)
            """;
        String at = "2026-12-16 11:00:00";
        db.update(event,"ADD",id,at,"2026-12-16 12:00:00");
        db.update(event,"REMOVE",null,null,"2026-12-16 13:00:00");
        db.update(event,"ADD",id,at,"2026-12-17 11:00:00");
        assertThrows(org.springframework.dao.DataAccessException.class,
                () -> db.update(event,"ADD",id,at,"2026-12-17 11:00:00.001"));
        assertThrows(org.springframework.dao.DataAccessException.class,
                () -> db.update(event,"REMOVE",id,at,"2026-12-16 13:00:00"));
        assertEquals(3, db.queryForObject("SELECT COUNT(*) FROM tea_favorite_log",Integer.class));

        var latest = Flyway.configure().dataSource(ds).target("10").load();
        assertEquals(1, latest.migrate().migrationsExecuted);
        assertEquals(0, latest.migrate().migrationsExecuted);
        assertEquals(before, db.queryForList("SELECT * FROM user_tea_favorite ORDER BY id"));
        assertEquals(3, db.queryForObject("SELECT COUNT(*) FROM tea_favorite_log", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='10' AND success=1", Integer.class));
        db.update("INSERT INTO user_tea_recommend_feedback(user_id,tea_id,feedback) VALUES(1,2,1)");
        assertThrows(org.springframework.dao.DuplicateKeyException.class,
                () -> db.update("INSERT INTO user_tea_recommend_feedback(user_id,tea_id,feedback) VALUES(1,2,-1)"));
        assertThrows(org.springframework.dao.DataAccessException.class,
                () -> db.update("INSERT INTO user_tea_recommend_feedback(user_id,tea_id,feedback) VALUES(1,3,0)"));
    }
}
