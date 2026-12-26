package com.example.backend.recommend;

import com.example.backend.recommend.vo.RecommendationReasonVO;

public enum RecommendationReasonType {
    POSITIVE_FEEDBACK("感兴趣"),
    FLAVOR_MATCH("符合口味"),
    WEATHER_MATCH("天气适宜"),
    STRENGTH_MATCH("浓度适宜"),
    PURPOSE_MATCH("符合饮茶目的");

    private final String title;

    RecommendationReasonType(String title) {
        this.title = title;
    }

    RecommendationReasonVO detail(String description) {
        return new RecommendationReasonVO(name(), title, description);
    }
}
