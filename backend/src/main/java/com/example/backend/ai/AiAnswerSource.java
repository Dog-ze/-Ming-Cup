package com.example.backend.ai;

/** 本轮生成回答时提供的参考资料，不由模型指定。 */
public enum AiAnswerSource {
    TEA_CATALOG, USER_PREFERENCE, USER_FAVORITES, USER_TEA_RECORDS, USER_RECOMMEND_FEEDBACK, LOCAL_WEATHER, AI_GENERAL
}
