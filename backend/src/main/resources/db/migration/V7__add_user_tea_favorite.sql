CREATE TABLE user_tea_favorite (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    tea_id BIGINT NOT NULL,
    status TINYINT NOT NULL DEFAULT 1 COMMENT '1已收藏，0已取消',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    favorited_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '最近一次收藏时间',
    UNIQUE KEY uk_user_tea (user_id, tea_id),
    KEY idx_favorite_user_status_time (user_id, status, favorited_at, id),
    KEY idx_favorite_tea_status (tea_id, status),
    KEY idx_favorite_status_time (status, favorited_at),
    CONSTRAINT chk_tea_favorite_status CHECK (status IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户茶叶收藏表';
