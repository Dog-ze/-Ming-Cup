-- V11 曾随初版构建启用过，保持其原有定义和校验和不变；
-- 客户端交付回执所需的字段通过新的迁移追加，避免已执行旧 V11 的数据库启动失败。
alter table ai_chat_request
    add column delivery_done_at datetime(3) null
        comment '向客户端写出 done 事件的时间，收到客户端回执后才可标记 SUCCESS'
        after delivery_started_at;
