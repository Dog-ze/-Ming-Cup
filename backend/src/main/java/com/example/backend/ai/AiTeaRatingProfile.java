package com.example.backend.ai;

import com.example.backend.entity.Tea;
import com.example.backend.entity.TeaRecord;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** 仅使用近期有效评分，不发送用户评论、照片、价格或记录主键。 */
final class AiTeaRatingProfile {
    private final List<TeaRecord> ratings;
    private final Set<String> likedCategories;

    AiTeaRatingProfile(List<TeaRecord> records) {
        ratings = records == null ? List.of() : records.stream()
                .filter(Objects::nonNull)
                .filter(r -> r.getTeaName() != null && r.getCategory() != null
                        && r.getRating() != null && r.getRating() >= 1 && r.getRating() <= 5)
                .limit(50).toList();
        likedCategories = ratings.stream().filter(r -> r.getRating() >= 4)
                .map(TeaRecord::getCategory).collect(Collectors.toUnmodifiableSet());
    }

    boolean hasRatings() { return !ratings.isEmpty(); }

    record Evidence(Long teaId, Integer latestRating, boolean likedCategory) {}

    private Evidence evidence(Tea tea) {
        Integer rating = ratings.stream()
                .filter(r -> r.getTeaName().trim().equals(tea.getName().trim())
                        && r.getCategory().equals(tea.getCategory()))
                .map(TeaRecord::getRating).findFirst().orElse(null);
        return new Evidence(tea.getId(), rating,
                tea.getCategory() != null && likedCategories.contains(tea.getCategory()));
    }

    List<Evidence> evidenceFor(List<Tea> candidates) {
        return candidates.stream().filter(AiAnswerSourceBuilder::usableTea)
                .filter(t -> t.getId() != null && t.getId() > 0)
                .map(this::evidence).filter(e -> e.latestRating() != null || e.likedCategory()).toList();
    }

    String positiveReason(Tea tea) {
        Evidence e = evidence(tea);
        if (e.latestRating() != null) {
            return e.latestRating() >= 4
                    ? "\n品茶参考：你最近给这款茶评了" + e.latestRating() + "星。" : "";
        }
        return e.likedCategory() ? "\n品茶参考：你近期对同类茶有较高评分。" : "";
    }
}
