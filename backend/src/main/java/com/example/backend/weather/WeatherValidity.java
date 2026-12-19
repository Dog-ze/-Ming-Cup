package com.example.backend.weather;

import com.example.backend.weather.vo.WeatherResponse;
import org.springframework.util.StringUtils;

import java.time.OffsetDateTime;

/**
 * 问茶可用天气的唯一判定规则。
 *
 * <p>公开天气接口可以使用 stale_cache 或 fallback 做降级展示；
 * AI 仅将仍在有效期内的 Open-Meteo 当前天气数据用作推荐依据。</p>
 */
public final class WeatherValidity {
    private static final String OPEN_METEO_SOURCE = "open-meteo";

    private WeatherValidity() {
    }

    public static boolean isReliableForChat(WeatherResponse weather, int maxAgeMinutes, OffsetDateTime now) {
        return weather != null
                && now != null
                && OPEN_METEO_SOURCE.equals(weather.source())
                && weather.updatedAt() != null
                && !weather.updatedAt().isBefore(now.minusMinutes(maxAgeMinutes))
                && !weather.updatedAt().isAfter(now)
                && StringUtils.hasText(weather.city())
                && StringUtils.hasText(weather.weatherText())
                && StringUtils.hasText(weather.climateTag())
                && weather.temperature() != null
                && weather.humidity() != null
                && weather.humidity() >= 0
                && weather.humidity() <= 100;
    }
}
