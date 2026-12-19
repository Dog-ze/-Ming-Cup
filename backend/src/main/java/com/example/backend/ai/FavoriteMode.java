package com.example.backend.ai;

/** 收藏数据的读取目的，不改变原有问茶意图和统计口径。 */
public enum FavoriteMode {
    NONE, LIST, PROFILE, ONLY_CURRENT, EXCLUDE_CURRENT, EXCLUDE_EVER, SIMILAR_NEW;

    public boolean isRecommendation() {
        return switch (this) {
            case ONLY_CURRENT, EXCLUDE_CURRENT, EXCLUDE_EVER, SIMILAR_NEW -> true;
            default -> false;
        };
    }
}
