package com.example.backend.ai.vo;

import com.example.backend.ai.AiAnswerSource;
import java.util.List;

/** 一轮问茶结束后随 done 事件返回的结构化卡片。 */
public record AiChatResult(AiChatBrewCard brewCard, List<AiChatTeaCard> recommendCards,
                           List<AiFollowUp> followUps, List<AiAnswerSource> sources, String recommendationState) {
    public AiChatResult(AiChatBrewCard brewCard, List<AiChatTeaCard> recommendCards,
                        List<AiFollowUp> followUps, List<AiAnswerSource> sources) {
        this(brewCard, recommendCards, followUps, sources, null);
    }
    public AiChatResult(AiChatBrewCard brewCard, List<AiChatTeaCard> recommendCards, List<AiFollowUp> followUps) {
        this(brewCard, recommendCards, followUps, List.of());
    }

    public AiChatResult(AiChatBrewCard brewCard, List<AiChatTeaCard> recommendCards) {
        this(brewCard, recommendCards, List.of());
    }

    public AiChatResult {
        recommendCards = recommendCards == null ? List.of() : List.copyOf(recommendCards);
        followUps = followUps == null ? List.of() : List.copyOf(followUps);
        sources = sources == null ? List.of() : List.copyOf(sources);
    }
}

