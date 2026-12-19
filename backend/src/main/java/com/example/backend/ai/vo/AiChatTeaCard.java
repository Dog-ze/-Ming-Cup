package com.example.backend.ai.vo;

import java.util.List;

/** 问茶推荐结果下方展示的茶叶卡片，字段全部来自启用的茶库记录。 */
public record AiChatTeaCard(
        Long teaId,
        String name,
        String category,
        String imageUrl,
        List<String> flavors,
        String caffeine,
        Integer brewTemp,
        Integer brewTime
) {
    public AiChatTeaCard {
        flavors = flavors == null ? List.of() : List.copyOf(flavors);
    }
}
