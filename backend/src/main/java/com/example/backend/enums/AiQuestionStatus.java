package com.example.backend.enums;

/** 问茶服务的处理结果，独立于模型返回的相关性和意图。 */
public enum AiQuestionStatus {
    PROCESSING, SUCCESS, OUT_OF_SCOPE, CLARIFICATION, TEA_NOT_FOUND, FAILED, REFUND_FAILED
}
