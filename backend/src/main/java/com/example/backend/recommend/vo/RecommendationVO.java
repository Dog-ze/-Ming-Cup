package com.example.backend.recommend.vo;

import java.util.List;

/** 一款茶的推荐结果，保留旧构造方法。 */
public record RecommendationVO(
        Long teaId, String name, String category, String imageUrl,
        Integer score, String reason, String recommendLogId,
        Integer brewTemp, Integer brewTime, List<String> flavorTags,
        List<String> reasonTags, List<RecommendationReasonVO> reasonDetails
) {
    public RecommendationVO(Long teaId, String name, String category, String imageUrl,
                            Integer score, String reason, String recommendLogId) {
        this(teaId, name, category, imageUrl, score, reason, recommendLogId,
                null, null, List.of(), List.of(), List.of());
    }

    public RecommendationVO(Long teaId, String name, String category, String imageUrl,
                            Integer score, String reason) {
        this(teaId, name, category, imageUrl, score, reason, null);
    }

    public RecommendationVO withRecommendLogId(Long logId) {
        return new RecommendationVO(teaId, name, category, imageUrl, score, reason,
                logId == null ? null : logId.toString(),
                brewTemp, brewTime, flavorTags, reasonTags, reasonDetails);
    }
}
