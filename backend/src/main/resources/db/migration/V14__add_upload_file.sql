-- S04 仅管理品茶记录图片。V13 已被记录幂等迁移占用，因此本迁移顺延为 V14。
-- 所有存量记录、上传目录和历史图片都不在本迁移中改写或删除。
-- 文件行在删除磁盘文件后仍保留为 DELETED，作为配额结算和清理尝试的审计记录。
CREATE TABLE upload_file (
    id BIGINT NOT NULL AUTO_INCREMENT,
    owner_user_id BIGINT NOT NULL COMMENT '上传时的用户，不随后续记录编辑改变',
    storage_name VARCHAR(128) NOT NULL COMMENT '服务端生成的文件名，不是客户端提供的 URL',
    extension VARCHAR(8) NOT NULL,
    content_type VARCHAR(32) NOT NULL,
    size_bytes BIGINT NOT NULL COMMENT '实际校验并写入的文件字节数',
    status VARCHAR(16) NOT NULL COMMENT 'RESERVED/ACTIVE/DELETE_PENDING/DELETED/FAILED',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    deleted_at DATETIME(3) NULL,
    last_cleanup_attempt_at DATETIME(3) NULL,
    cleanup_attempts INT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_upload_file_storage_name (storage_name),
    KEY idx_upload_file_owner_status (owner_user_id, status),
    KEY idx_upload_file_status_updated (status, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='品茶记录上传文件台账';

CREATE TABLE upload_quota (
    user_id BIGINT NOT NULL,
    used_bytes BIGINT NOT NULL DEFAULT 0 COMMENT 'RESERVED/ACTIVE/DELETE_PENDING 文件大小之和',
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='品茶记录图片配额';

CREATE TABLE upload_file_reference (
    file_id BIGINT NOT NULL,
    record_id BIGINT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (file_id, record_id),
    KEY idx_upload_file_reference_record (record_id),
    CONSTRAINT fk_upload_file_reference_file FOREIGN KEY (file_id) REFERENCES upload_file (id),
    CONSTRAINT fk_upload_file_reference_record FOREIGN KEY (record_id) REFERENCES tea_record (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='品茶记录与受管图片的引用关系';

-- 注意：不在这里把旧 tea_record.images 回填成引用。它们属于未认领历史数据，
-- 只能由核对工具列出候选，不能凭 URL 猜测所有者或删除。
