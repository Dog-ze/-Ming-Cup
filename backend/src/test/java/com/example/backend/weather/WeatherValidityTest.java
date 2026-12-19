package com.example.backend.weather;

import com.example.backend.weather.vo.WeatherResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class WeatherValidityTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-01-01T12:00:00+08:00");

    @Test
    void acceptsFreshMeasuredWeatherWithAllPromptFields() {
        assertThat(WeatherValidity.isReliableForChat(valid(), 30, NOW)).isTrue();
    }

    @Test
    void acceptsTheExactCacheBoundaryAndRejectsAnythingOlder() {
        assertThat(WeatherValidity.isReliableForChat(
                weather("open-meteo", NOW.minusMinutes(30), "泉州", "晴", "mild", BigDecimal.TEN, 60), 30, NOW))
                .isTrue();
        assertThat(WeatherValidity.isReliableForChat(
                weather("open-meteo", NOW.minusMinutes(30).minusNanos(1), "泉州", "晴", "mild", BigDecimal.TEN, 60), 30, NOW))
                .isFalse();
        assertThat(WeatherValidity.isReliableForChat(
                weather("open-meteo", NOW.minusHours(2), "泉州", "晴", "mild", BigDecimal.TEN, 60), 30, NOW))
                .isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"stale_cache", "fallback", "unknown", "live"})
    void rejectsAnythingThatIsNotMeasuredByOpenMeteo(String source) {
        assertThat(WeatherValidity.isReliableForChat(
                weather(source, NOW.minusMinutes(1), "泉州", "晴", "mild", BigDecimal.TEN, 60), 30, NOW))
                .isFalse();
    }

    @Test
    void rejectsFallbackEvenWhenItsTimestampLooksFresh() {
        assertThat(WeatherValidity.isReliableForChat(
                weather("fallback", NOW, "泉州", "天气服务暂不可用", "mild", new BigDecimal("22.0"), 60), 30, NOW))
                .isFalse();
    }

    @Test
    void rejectsMissingOrBlankPromptFields() {
        assertThat(WeatherValidity.isReliableForChat(null, 30, NOW)).isFalse();
        assertThat(WeatherValidity.isReliableForChat(valid(), 30, null)).isFalse();
        assertThat(WeatherValidity.isReliableForChat(
                weather("open-meteo", null, "泉州", "晴", "mild", BigDecimal.TEN, 60), 30, NOW)).isFalse();
        assertThat(WeatherValidity.isReliableForChat(
                weather("open-meteo", NOW, null, "晴", "mild", BigDecimal.TEN, 60), 30, NOW)).isFalse();
        assertThat(WeatherValidity.isReliableForChat(
                weather("open-meteo", NOW, " ", "晴", "mild", BigDecimal.TEN, 60), 30, NOW)).isFalse();
        assertThat(WeatherValidity.isReliableForChat(
                weather("open-meteo", NOW, "泉州", null, "mild", BigDecimal.TEN, 60), 30, NOW)).isFalse();
        assertThat(WeatherValidity.isReliableForChat(
                weather("open-meteo", NOW, "泉州", " ", "mild", BigDecimal.TEN, 60), 30, NOW)).isFalse();
        assertThat(WeatherValidity.isReliableForChat(
                weather("open-meteo", NOW, "泉州", "晴", null, BigDecimal.TEN, 60), 30, NOW)).isFalse();
        assertThat(WeatherValidity.isReliableForChat(
                weather("open-meteo", NOW, "泉州", "晴", " ", BigDecimal.TEN, 60), 30, NOW)).isFalse();
        assertThat(WeatherValidity.isReliableForChat(
                weather("open-meteo", NOW, "泉州", "晴", "mild", null, 60), 30, NOW)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 101})
    void rejectsOutOfRangeHumidity(int humidity) {
        assertThat(WeatherValidity.isReliableForChat(
                weather("open-meteo", NOW, "泉州", "晴", "mild", BigDecimal.TEN, humidity), 30, NOW))
                .isFalse();
    }

    @Test
    void rejectsMissingHumidity() {
        assertThat(WeatherValidity.isReliableForChat(
                weather("open-meteo", NOW, "泉州", "晴", "mild", BigDecimal.TEN, null), 30, NOW))
                .isFalse();
    }

    private WeatherResponse valid() {
        return weather("open-meteo", NOW.minusMinutes(5), "泉州", "晴", "mild", BigDecimal.TEN, 60);
    }

    private WeatherResponse weather(String source, OffsetDateTime updatedAt, String city, String weatherText,
                                    String climateTag, BigDecimal temperature, Integer humidity) {
        return new WeatherResponse(city, null, null, temperature, humidity, weatherText,
                climateTag, source, updatedAt);
    }
}
