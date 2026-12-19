package com.example.backend.recommend.vo;

/** 一款茶的推荐结果，保留旧构造方法。 */
public record RecommendationVO(
        Long teaId, String name, String category, String imageUrl,
        Integer score, String reason, String recommendLogId
) {
    public RecommendationVO(Long teaId, String name, String category, String imageUrl,
                            Integer score, String reason) {
        this(teaId, name, category, imageUrl, score, reason, null);
    }

    public RecommendationVO withRecommendLogId(Long logId) {
        return new RecommendationVO(teaId, name, category, imageUrl, score, reason,
                logId == null ? null : logId.toString());
    }
}
