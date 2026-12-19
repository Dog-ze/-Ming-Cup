-- 前提：已完成 L02 的迁移检查。当前仓库中 V12 已被 AI 聊天相关迁移占用，
-- 因此本迁移顺延为 V13，避免重复版本号导致 Flyway 启动失败。
-- 历史记录 operation_id 为 NULL，MySQL 唯一索引允许同一用户存在多条 NULL。
ALTER TABLE tea_record
    ADD COLUMN operation_id VARCHAR(64)
        CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL
        COMMENT '同一用户一次创建的幂等标识；历史数据为空' AFTER images,
    ADD UNIQUE KEY uk_tea_record_user_operation (user_id, operation_id);
