package com.example.backend.ai;

import com.example.backend.entity.Tea;
import com.example.backend.weather.WeatherService;
import com.example.backend.weather.WeatherValidity;
import com.example.backend.weather.vo.WeatherResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

import static com.example.backend.ai.AiAnswerSource.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AiAnswerSourceBuilderTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-01-01T12:00:00+08:00");

    private WeatherService weatherService;
    private AiAnswerSourceBuilder builder;

    @BeforeEach
    void setUp() {
        weatherService = mock(WeatherService.class);
        when(weatherService.isUsableForChat(any())).thenAnswer(invocation -> {
            WeatherResponse weather = invocation.getArgument(0);
            return WeatherValidity.isReliableForChat(weather, 30, NOW);
        });
        builder = new AiAnswerSourceBuilder(weatherService);
    }

    @Test
    void reportsOnlySuppliedSourcesInOrder() {
        Tea tea = new Tea();
        tea.setName("龙井");
        tea.setEnabled(1);
        var valid = weather("open-meteo", 60);
        assertThat(builder.build(List.of(tea), true, valid))
                .containsExactly(TEA_CATALOG, USER_PREFERENCE, LOCAL_WEATHER);
        assertThat(builder.build(List.of(tea), false, null)).containsExactly(TEA_CATALOG);
        assertThat(builder.build(List.of(), true, null)).containsExactly(USER_PREFERENCE);
        assertThat(builder.build(null, false, valid)).containsExactly(LOCAL_WEATHER);
        tea.setEnabled(0);
        assertThat(builder.build(List.of(tea), false, null)).containsExactly(AI_GENERAL);
        tea.setEnabled(1);
        tea.setName(" ");
        assertThat(builder.build(List.of(tea), false, null)).containsExactly(AI_GENERAL);
    }

    @ParameterizedTest
    @ValueSource(strings = {"fallback", "stale_cache", "unknown", "live"})
    void rejectsUntrustedWeather(String source) {
        assertThat(builder.build(null, false, weather(source, 60))).containsExactly(AI_GENERAL);
    }

    @Test
    void rejectsExpiredMeasuredWeatherEvenWithAFirstPartySource() {
        assertThat(builder.build(null, false, weatherAt(NOW.minusMinutes(30).minusNanos(1))))
                .containsExactly(AI_GENERAL);
        assertThat(builder.isValidWeather(weatherAt(NOW.minusMinutes(30).minusNanos(1)))).isFalse();
    }

    @Test
    void acceptsMeasuredWeatherAtTheCacheBoundary() {
        var atBoundary = weatherAt(NOW.minusMinutes(30));
        assertThat(builder.isValidWeather(atBoundary)).isTrue();
        assertThat(builder.build(null, false, atBoundary)).containsExactly(LOCAL_WEATHER);
    }

    @Test
    void rejectsMissingPromptFieldsEvenWhenTheSourceIsOpenMeteo() {
        assertThat(builder.isValidWeather(new WeatherResponse(
                "泉州", null, null, BigDecimal.TEN, 60, "晴", "mild", "open-meteo", null))).isFalse();
        assertThat(builder.isValidWeather(new WeatherResponse(
                null, null, null, BigDecimal.TEN, 60, "晴", "mild", "open-meteo", NOW))).isFalse();
        assertThat(builder.isValidWeather(new WeatherResponse(
                "泉州", null, null, BigDecimal.TEN, 60, " ", "mild", "open-meteo", NOW))).isFalse();
        assertThat(builder.isValidWeather(new WeatherResponse(
                "泉州", null, null, BigDecimal.TEN, 60, "晴", null, "open-meteo", NOW))).isFalse();
        assertThat(builder.isValidWeather(new WeatherResponse(
                "泉州", null, null, null, 60, "晴", "mild", "open-meteo", NOW))).isFalse();
    }

    @Test
    void rejectsInvalidHumidity() {
        for (Integer humidity : new Integer[]{null, -1, 101}) {
            assertThat(builder.isValidWeather(weather("open-meteo", humidity))).isFalse();
        }
    }

    @Test
    void delegatesWeatherTrustToWeatherService() {
        WeatherResponse valid = weather("open-meteo", 60);

        assertThat(builder.isValidWeather(valid)).isTrue();

        verify(weatherService).isUsableForChat(valid);
    }

    @Test
    void feedbackSourceReplacesGeneralAndPreservesOrder() {
        assertThat(AiAnswerSourceBuilder.withRecommendFeedback(List.of(AI_GENERAL)))
                .containsExactly(USER_RECOMMEND_FEEDBACK);
        assertThat(AiAnswerSourceBuilder.withRecommendFeedback(List.of(TEA_CATALOG, USER_TEA_RECORDS, LOCAL_WEATHER)))
                .containsExactly(TEA_CATALOG, USER_TEA_RECORDS, USER_RECOMMEND_FEEDBACK, LOCAL_WEATHER);
    }

    private WeatherResponse weather(String source, Integer humidity) {
        return new WeatherResponse("泉州", null, null, BigDecimal.TEN, humidity, "晴",
                "mild", source, NOW.minusMinutes(5));
    }

    private WeatherResponse weatherAt(OffsetDateTime updatedAt) {
        return new WeatherResponse("泉州", null, null, BigDecimal.TEN, 60, "晴",
                "mild", "open-meteo", updatedAt);
    }
}
