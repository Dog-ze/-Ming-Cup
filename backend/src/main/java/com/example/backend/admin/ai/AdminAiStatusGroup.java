package com.example.backend.admin.ai;

/** 仅用于管理员筛选，不写入问答日志。 */
public enum AdminAiStatusGroup {
    NORMAL,
    FAILED_ONLY,
    FINISHED
}
