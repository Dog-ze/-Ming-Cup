package com.example.backend.recommend.vo;

import com.example.backend.weather.vo.WeatherResponse;

import java.util.List;

/**
 * 整个推荐接口的返回结果
 * @param weather
 * @param personalized
 * @param recommendations
 * @param weatherReliable 后端按问茶天气规则判定的可信结果，前端不重复维护规则
 */
public record RecommendResponseVO(
        WeatherResponse weather,
        boolean personalized,
        List<RecommendationVO> recommendations,
        boolean weatherReliable,
        boolean hasMore
) {
    public RecommendResponseVO(WeatherResponse weather, boolean personalized,
                               List<RecommendationVO> recommendations, boolean weatherReliable) {
        this(weather, personalized, recommendations, weatherReliable, false);
    }

    public RecommendResponseVO withRecommendations(List<RecommendationVO> cards) {
        return new RecommendResponseVO(weather, personalized, List.copyOf(cards), weatherReliable, hasMore);
    }

    /** 兼容只关心天气展示值和推荐列表的旧调用方与测试。 */
    public RecommendResponseVO(WeatherResponse weather, boolean personalized,
                               List<RecommendationVO> recommendations) {
        this(weather, personalized, recommendations, false);
    }
}
