-- 时间统一由应用按 Asia/Shanghai 写入。保留 V7 收藏状态，不回填历史事件。
ALTER TABLE `user`
    ADD COLUMN analytics_enabled TINYINT NOT NULL DEFAULT 0 COMMENT '统计采集：0关闭，1开启',
    ADD CONSTRAINT chk_user_analytics_enabled CHECK (analytics_enabled IN (0,1));

CREATE TABLE tea_recommend_log (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    tea_id BIGINT NOT NULL,
    tea_name_snapshot VARCHAR(64) NOT NULL,
    category_snapshot VARCHAR(32) NOT NULL,
    province_code VARCHAR(16) NOT NULL DEFAULT 'UNKNOWN',
    province_name VARCHAR(64) NOT NULL DEFAULT '未知地区',
    city_code VARCHAR(16) NOT NULL DEFAULT 'UNKNOWN',
    city_name VARCHAR(64) NOT NULL DEFAULT '未知地区',
    location_source VARCHAR(32) NOT NULL DEFAULT 'UNKNOWN',
    CHECK (
        (location_source = 'UNKNOWN' AND province_code = 'UNKNOWN' AND city_code = 'UNKNOWN')
        OR (location_source IN ('GPS','MANUAL','CONFIRMED_PROFILE')
            AND province_code REGEXP '^[0-9]{2}0000$'
            AND city_code REGEXP '^[0-9]{6}$'
            AND LEFT(province_code,2) = LEFT(city_code,2)
            AND province_name NOT IN ('','未知地区') AND city_name NOT IN ('','未知地区'))
    ),
    recommend_date DATE NOT NULL,
    personalized TINYINT NOT NULL DEFAULT 0 CHECK (personalized IN (0,1)),
    climate_tag VARCHAR(64),
    algorithm_version VARCHAR(32) NOT NULL,
    first_recommended_at DATETIME(3) NOT NULL,
    last_recommended_at DATETIME(3) NOT NULL,
    CHECK (first_recommended_at <= last_recommended_at
        AND DATE(first_recommended_at) = recommend_date AND DATE(last_recommended_at) = recommend_date),
    UNIQUE KEY uk_recommend_daily (user_id, recommend_date, province_code, city_code, tea_id),
    KEY idx_recommend_region_date (recommend_date, province_code, city_code, tea_id, user_id),
    KEY idx_recommend_user_tea_time (user_id, tea_id, last_recommended_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='每日去重的茶叶推荐记录';

CREATE TABLE tea_favorite_log (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    tea_id BIGINT NOT NULL,
    tea_name_snapshot VARCHAR(64) NOT NULL,
    category_snapshot VARCHAR(32) NOT NULL,
    province_code VARCHAR(16) NOT NULL DEFAULT 'UNKNOWN',
    province_name VARCHAR(64) NOT NULL DEFAULT '未知地区',
    city_code VARCHAR(16) NOT NULL DEFAULT 'UNKNOWN',
    city_name VARCHAR(64) NOT NULL DEFAULT '未知地区',
    location_source VARCHAR(32) NOT NULL DEFAULT 'UNKNOWN',
    CHECK (
        (location_source = 'UNKNOWN' AND province_code = 'UNKNOWN' AND city_code = 'UNKNOWN')
        OR (location_source IN ('GPS','MANUAL','CONFIRMED_PROFILE')
            AND province_code REGEXP '^[0-9]{2}0000$'
            AND city_code REGEXP '^[0-9]{6}$'
            AND LEFT(province_code,2) = LEFT(city_code,2)
            AND province_name NOT IN ('','未知地区') AND city_name NOT IN ('','未知地区'))
    ),
    `action` VARCHAR(16) NOT NULL CHECK (`action` IN ('ADD','REMOVE')),
    operation_source VARCHAR(32) NOT NULL DEFAULT 'UNKNOWN'
        CHECK (operation_source IN ('HOME','FAVORITES','UNKNOWN')),
    recommend_log_id BIGINT NULL,
    attributed_at DATETIME(3) NULL COMMENT '归因时使用的推荐时间快照',
    created_at DATETIME(3) NOT NULL,
    CHECK ((recommend_log_id IS NULL AND attributed_at IS NULL)
        OR (`action` = 'ADD' AND recommend_log_id IS NOT NULL AND attributed_at IS NOT NULL
            AND created_at BETWEEN attributed_at AND DATE_ADD(attributed_at, INTERVAL 24 HOUR))),
    KEY idx_favorite_region_time (created_at, province_code, city_code, `action`, tea_id, user_id),
    KEY idx_favorite_recommend (recommend_log_id, `action`, user_id),
    KEY idx_favorite_user_time (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='茶叶收藏及取消历史';
