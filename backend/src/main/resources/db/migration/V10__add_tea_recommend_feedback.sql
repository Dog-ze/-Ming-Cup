CREATE TABLE user_tea_recommend_feedback (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL COMMENT '用户ID',
    tea_id BIGINT NOT NULL COMMENT '茶叶ID',
    feedback TINYINT NOT NULL COMMENT '1感兴趣，-1不感兴趣',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_feedback_user_tea (user_id, tea_id),
    KEY idx_feedback_tea (tea_id),
    CONSTRAINT chk_recommend_feedback CHECK (feedback IN (-1, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户AI茶叶推荐反馈表';
