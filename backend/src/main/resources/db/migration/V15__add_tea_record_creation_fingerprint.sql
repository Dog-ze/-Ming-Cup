ALTER TABLE tea_record
    ADD COLUMN creation_fingerprint BINARY(32) NULL
        COMMENT '首次创建内容的指纹，用于区分断网重试与同一操作标识的不同内容'
        AFTER operation_id;
