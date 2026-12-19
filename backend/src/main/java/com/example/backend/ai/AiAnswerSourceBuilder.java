package com.example.backend.ai;

import com.example.backend.entity.Tea;
import com.example.backend.weather.WeatherService;
import com.example.backend.weather.vo.WeatherResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

@Component
@RequiredArgsConstructor
public class AiAnswerSourceBuilder {
    private final WeatherService weatherService;

    public static List<AiAnswerSource> withRecommendFeedback(List<AiAnswerSource> sources) {
        var result = new ArrayList<>(sources);
        result.remove(AiAnswerSource.AI_GENERAL);
        if (!result.contains(AiAnswerSource.USER_RECOMMEND_FEEDBACK)) {
            int index = result.indexOf(AiAnswerSource.LOCAL_WEATHER);
            result.add(index < 0 ? result.size() : index, AiAnswerSource.USER_RECOMMEND_FEEDBACK);
        }
        return List.copyOf(result);
    }

    public static boolean usableTea(Tea tea) {
        return tea != null && Integer.valueOf(1).equals(tea.getEnabled()) && StringUtils.hasText(tea.getName());
    }

    /** 这里不再维护另一套有效期规则；来源标签与提示词信任同一天气结论。 */
    public boolean isValidWeather(WeatherResponse weather) {
        return weather != null && weatherService.isUsableForChat(weather);
    }

    public List<AiAnswerSource> build(List<Tea> teas, boolean hasPreference, WeatherResponse weather) {
        return build(teas, hasPreference, weather, false);
    }

    public List<AiAnswerSource> build(List<Tea> teas, boolean hasPreference, WeatherResponse weather,
                                      boolean hasFavorites) {
        return build(teas, hasPreference, weather, hasFavorites, false);
    }

    public List<AiAnswerSource> build(List<Tea> teas, boolean hasPreference, WeatherResponse weather,
                                      boolean hasFavorites, boolean hasTeaRecords) {
        var sources = new ArrayList<AiAnswerSource>();
        if (teas != null && teas.stream().anyMatch(AiAnswerSourceBuilder::usableTea)) {
            sources.add(AiAnswerSource.TEA_CATALOG);
        }
        if (hasPreference) sources.add(AiAnswerSource.USER_PREFERENCE);
        if (hasFavorites) sources.add(AiAnswerSource.USER_FAVORITES);
        if (hasTeaRecords) sources.add(AiAnswerSource.USER_TEA_RECORDS);
        if (isValidWeather(weather)) sources.add(AiAnswerSource.LOCAL_WEATHER);
        return sources.isEmpty() ? List.of(AiAnswerSource.AI_GENERAL) : List.copyOf(sources);
    }
}
