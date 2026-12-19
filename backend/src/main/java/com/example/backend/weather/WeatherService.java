package com.example.backend.weather;

import com.example.backend.common.BizException;
import com.example.backend.entity.User;
import com.example.backend.mapper.UserMapper;
import com.example.backend.security.CurrentUser;
import com.example.backend.weather.client.OpenMeteoClient;
import com.example.backend.weather.dto.GeoLocation;
import com.example.backend.weather.vo.WeatherResponse;
import com.github.benmanes.caffeine.cache.Cache;
import lombok.AllArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;

@Service
@AllArgsConstructor
public class WeatherService {

    private final OpenMeteoClient openMeteoClient;
    private final WeatherProperties properties;
    private final UserMapper userMapper;
    @Qualifier("weatherCache")
    private final Cache<String, WeatherResponse> weatherCache;
    @Qualifier("lastSuccessfulWeatherCache")
    private final Cache<String, WeatherResponse> lastSuccessfulWeatherCache;
    private final Clock clock;

    /** 公开天气和旧版问茶只看本次输入，缺失时使用系统默认地点。 */
    public WeatherResponse getPublicWeather(String city, BigDecimal longitude, BigDecimal latitude) {
        return lookup(city, longitude, latitude, null);
    }

    /** 同步推荐和泡茶建议允许使用当前登录用户的资料兜底。 */
    public WeatherResponse getWeather(String city, BigDecimal longitude, BigDecimal latitude) {
        return lookup(city, longitude, latitude, CurrentUser.idOrNull());
    }

    private WeatherResponse lookup(String city, BigDecimal longitude, BigDecimal latitude, Long profileUserId) {
        validateCoordinates(longitude, latitude);
        GeoLocation location = resolveLocation(city, longitude, latitude, profileUserId);
        return loadWeather(location);
    }

    /** 问茶只取用户已确认地点的天气，解析失败时不切换到其他城市。 */
    public WeatherResponse getWeatherForChat(String city, BigDecimal longitude, BigDecimal latitude) {
        validateCoordinates(longitude, latitude);
        GeoLocation location = longitude == null ? geocode(city)
                : new GeoLocation(city == null || city.isBlank() ? "当前位置" : city.trim(), longitude, latitude);
        if (location == null) return null;
        WeatherResponse weather = loadWeather(location);
        return isUsableForChat(weather) ? weather : null;
    }

    /** AI 模块与天气模块共用这一处规则，避免来源、字段或有效期校验发生漂移。 */
    public boolean isUsableForChat(WeatherResponse weather) {
        return WeatherValidity.isReliableForChat(
                weather, properties.getCacheMinutes(), OffsetDateTime.now(clock));
    }

    private WeatherResponse loadWeather(GeoLocation location) {
        String cacheKey = location.longitude().stripTrailingZeros() + ","
                + location.latitude().stripTrailingZeros();

        WeatherResponse fresh = weatherCache.getIfPresent(cacheKey);
        if (isUsableForChat(fresh)) {
            // 气象数据可按坐标复用，地点名称属于本次请求。
            return new WeatherResponse(
                    location.city(), location.longitude(), location.latitude(), fresh.temperature(),
                    fresh.humidity(), fresh.weatherText(), fresh.climateTag(), fresh.source(), fresh.updatedAt()
            );
        }

        WeatherResponse latest;
        try {
            latest = openMeteoClient.fetch(
                    location.city(),
                    location.longitude(),
                    location.latitude()
            );
        } catch (Exception ignored) {
            latest = null;
        }

        if (isUsableForChat(latest)) {
            weatherCache.put(cacheKey, latest);
            lastSuccessfulWeatherCache.put(cacheKey, latest);
            return latest;
        }

        OffsetDateTime now = OffsetDateTime.now(clock);
        int staleMinutes = properties.getStaleCacheMinutes();
        WeatherResponse stale = lastSuccessfulWeatherCache.getIfPresent(cacheKey);
        if (!WeatherValidity.isReliableForChat(stale, staleMinutes, now)) {
            stale = null;
        }
        if (WeatherValidity.isReliableForChat(latest, staleMinutes, now)
                && (stale == null || latest.updatedAt().isAfter(stale.updatedAt()))) {
            lastSuccessfulWeatherCache.put(cacheKey, latest);
            stale = latest;
        }
        if (stale != null) {
            return new WeatherResponse(
                    location.city(), location.longitude(), location.latitude(), stale.temperature(),
                    stale.humidity(), stale.weatherText(), stale.climateTag(),
                    "stale_cache", stale.updatedAt()
            );
        }
        return fallback(location);
    }

    /*
     * 决定使用哪个城市和坐标。
     *
     * 顺序：
     * 1. 前端传了经纬度。
     * 2. 前端传了城市。
     * 3. 仅允许资料兜底的业务可读取登录用户保存的经纬度。
     * 4. 登录用户资料中保存的城市。
     * 5. 系统配置的默认地点。
     */
    private GeoLocation resolveLocation(String city, BigDecimal longitude, BigDecimal latitude,
                                        Long profileUserId) {
        if (longitude != null) {
            return new GeoLocation(
                    city == null || city.isBlank() ? "当前位置" : city.trim(),
                    longitude,
                    latitude
            );
        }
        GeoLocation requestCityLocation = geocode(city);
        if (requestCityLocation != null) {
            return requestCityLocation;
        }
        GeoLocation profileLocation = getProfileLocation(profileUserId);
        if (profileLocation != null) {
            return profileLocation;
        }
        return defaultLocation();
    }

    /*
     * 通过城市名称查询经纬度。
     * 查询失败时返回 null，不让接口直接报错。
     */
    private GeoLocation geocode(String city) {
        if (city == null || city.isBlank()) {
            return null;
        }

        String requestedCity = city.trim();
        GeoLocation location = tryGeocode(requestedCity);
        if (location != null) {
            return location;
        }

        // Open-Meteo 对“无锡”“苏州”识别正常，但部分情况下无法识别“无锡市”“苏州市”。
        // 去掉“市”后重试，同时仍保留用户原本选择的完整城市名称用于页面展示。
        if (requestedCity.endsWith("市") && requestedCity.length() > 1) {
            GeoLocation simplifiedLocation = tryGeocode(
                    requestedCity.substring(0, requestedCity.length() - 1)
            );
            if (simplifiedLocation != null) {
                return new GeoLocation(
                        requestedCity,
                        simplifiedLocation.longitude(),
                        simplifiedLocation.latitude()
                );
            }
        }
        return null;
    }

    /**
     * 调用外部地理编码服务；异常时返回 null，交由上层继续尝试或使用默认城市。
     */
    private GeoLocation tryGeocode(String city) {
        try {
            return openMeteoClient.geocode(city);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 只使用上层传入的身份，公开请求传 null，禁止查询用户表。 */
    private GeoLocation getProfileLocation(Long userId) {
        if (userId == null) {
            return null;
        }

        User user = userMapper.selectById(userId);
        if (user == null) {
            return null;
        }
        if (user.getLongitude() != null && user.getLatitude() != null) {
            return new GeoLocation(
                    user.getCity(),
                    user.getLongitude(),
                    user.getLatitude()
            );
        }
        return geocode(user.getCity());
    }

    /*
     * 检查前端传来的坐标。
     */
    private void validateCoordinates(BigDecimal longitude, BigDecimal latitude) {
        if ((longitude == null) != (latitude == null)) {
            throw new BizException(400, "经度和纬度必须同时传入");
        }
        if (longitude == null) {
            return;
        }

        if (
                longitude.compareTo(new BigDecimal("-180")) < 0
                        || longitude.compareTo(new BigDecimal("180")) > 0
        ) {
            throw new BizException(400, "经度必须在 -180 到 180 之间");
        }

        if (
                latitude.compareTo(new BigDecimal("-90")) < 0
                        || latitude.compareTo(new BigDecimal("90")) > 0
        ) {
            throw new BizException(400, "纬度必须在 -90 到 90 之间");
        }
    }

    /*
     * 北京默认地点。
     */
    private GeoLocation defaultLocation() {
        return new GeoLocation(
                properties.getDefaultCity(),
                properties.getDefaultLongitude(),
                properties.getDefaultLatitude()
        );
    }

    /*
     * 天气网站出错时，返回备用天气。
     */
    private WeatherResponse fallback(GeoLocation location) {
        return new WeatherResponse(
                location.city(),
                location.longitude(),
                location.latitude(),
                new BigDecimal("22.0"),
                60,
                "天气服务暂不可用",
                "mild",
                "fallback",
                OffsetDateTime.now(clock)
        );
    }
}
