-- 每次问茶最多实际重试一次。保留首次失败信息，最终结果仍由 status 和 error_* 表示。
ALTER TABLE ai_question_log
    ADD COLUMN retry_stage VARCHAR(32) NULL,
    ADD COLUMN retry_reason VARCHAR(64) NULL,
    ADD COLUMN retry_elapsed_ms BIGINT NULL,
    ADD COLUMN retry_delay_ms INT NULL;
