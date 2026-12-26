package com.example.backend.weather;

import com.example.backend.common.BizException;
import com.example.backend.entity.User;
import com.example.backend.mapper.UserMapper;
import com.example.backend.security.CurrentUser;
import com.example.backend.weather.client.OpenMeteoClient;
import com.example.backend.weather.dto.GeoLocation;
import com.example.backend.weather.vo.WeatherResponse;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WeatherServiceTest {

    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-01-01T12:00:00+08:00");
    private static final Clock CLOCK = Clock.fixed(NOW.toInstant(), ZoneOffset.ofHours(8));

    @Mock
    private OpenMeteoClient openMeteoClient;

    @Mock
    private UserMapper userMapper;

    private Cache<String, WeatherResponse> weatherCache;
    private Cache<String, WeatherResponse> lastSuccessfulWeatherCache;
    private WeatherService weatherService;
    private final WeatherRequests requests = new WeatherRequests();
    private final WeatherProperties properties = new WeatherProperties();

    @BeforeEach
    void setUp() {
        weatherCache = Caffeine.newBuilder().build();
        lastSuccessfulWeatherCache = Caffeine.newBuilder().build();
        weatherService = new WeatherService(
                openMeteoClient,
                properties,
                userMapper,
                weatherCache,
                lastSuccessfulWeatherCache,
                CLOCK, requests
        );
    }

    @Test
    void retriesNetworkFailureOnceAndCachesRecoveredReading() {
        var reading = weather("北京市");
        when(openMeteoClient.fetch(any(), any(), any()))
                .thenThrow(new ResourceAccessException("offline")).thenReturn(reading);
        assertThat(weatherService.getPublicWeather(null, null, null)).isEqualTo(reading);
        assertThat(weatherService.getPublicWeather(null, null, null)).isEqualTo(reading);
        verify(openMeteoClient, times(2)).fetch(any(), any(), any());
    }

    @Test
    void exhaustedRetriesUseLastReadingWithoutGivingItFreshStatus() {
        var previous = weatherAt("北京市", "open-meteo", NOW.minusHours(1));
        lastSuccessfulWeatherCache.put("116.4074,39.9042", previous);
        when(openMeteoClient.fetch(any(), any(), any()))
                .thenThrow(new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE));
        var result = weatherService.getPublicWeather(null, null, null);
        assertThat(result.source()).isEqualTo("stale_cache");
        assertThat(result.updatedAt()).isEqualTo(previous.updatedAt());
        assertThat(weatherService.isUsableForChat(result)).isFalse();
        verify(openMeteoClient, times(2)).fetch(any(), any(), any());
    }

    @Test
    void doesNotRetryRateLimitOrCacheFallback() {
        when(openMeteoClient.fetch(any(), any(), any()))
                .thenThrow(new HttpClientErrorException(HttpStatus.TOO_MANY_REQUESTS));
        assertThat(weatherService.getPublicWeather(null, null, null).source()).isEqualTo("fallback");
        verify(openMeteoClient).fetch(any(), any(), any());
        assertThat(lastSuccessfulWeatherCache.asMap()).isEmpty();
        assertThat(weatherCache.asMap()).isEmpty();
    }

    @Test
    void geocodeAndForecastShareOneRetry() {
        when(openMeteoClient.geocode("杭州市")).thenThrow(new ResourceAccessException("offline"))
                .thenReturn(new GeoLocation("杭州市", BigDecimal.ONE, BigDecimal.TEN));
        when(openMeteoClient.fetch(any(), any(), any())).thenThrow(new ResourceAccessException("offline"));
        assertThat(weatherService.getWeatherForChat("杭州市", null, null)).isNull();
        verify(openMeteoClient, times(2)).geocode("杭州市");
        verify(openMeteoClient).fetch(any(), any(), any());
    }

    @Test
    void totalTimeoutCancelsSlowCallWithoutStartingAnotherRequest() {
        properties.setTotalTimeoutSeconds(1);
        when(openMeteoClient.fetch(any(), any(), any())).thenAnswer(call -> {
            Thread.sleep(5000);
            return weather("北京市");
        });
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(3),
                () -> assertThat(weatherService.getPublicWeather(null, null, null).source()).isEqualTo("fallback"));
        verify(openMeteoClient).fetch(any(), any(), any());
    }

    @Test
    void cityLookupFailureUsesDefaultCityInsteadOfThrowingException() {
        when(openMeteoClient.geocode("杭州市"))
                .thenThrow(new RuntimeException("天气网站连接失败"));
        when(openMeteoClient.fetch(
                "北京市",
                new BigDecimal("116.4074"),
                new BigDecimal("39.9042")
        )).thenReturn(weather("北京市"));

        WeatherResponse result = weatherService.getWeather("杭州市", null, null);

        assertThat(result.city()).isEqualTo("北京市");
    }

    @Test
    void cityNameEndingWithShiRetriesWithoutSuffix() {
        GeoLocation wuxi = new GeoLocation(
                "无锡",
                new BigDecimal("120.29"),
                new BigDecimal("31.57")
        );
        when(openMeteoClient.geocode("无锡市")).thenReturn(null);
        when(openMeteoClient.geocode("无锡")).thenReturn(wuxi);
        when(openMeteoClient.fetch(
                "无锡市",
                new BigDecimal("120.29"),
                new BigDecimal("31.57")
        )).thenReturn(weather("无锡市"));

        WeatherResponse result = weatherService.getWeather("无锡市", null, null);

        assertThat(result.city()).isEqualTo("无锡市");
        verify(openMeteoClient).geocode("无锡");
    }

    @Test
    void sameLocationUsesCache() {
        GeoLocation hangzhou = new GeoLocation(
                "杭州市",
                new BigDecimal("120.1551"),
                new BigDecimal("30.2741")
        );
        when(openMeteoClient.geocode("杭州市")).thenReturn(hangzhou);
        when(openMeteoClient.fetch(
                "杭州市",
                new BigDecimal("120.1551"),
                new BigDecimal("30.2741")
        )).thenReturn(weather("杭州市"));

        weatherService.getWeather("杭州市", null, null);
        weatherService.getWeather("杭州市", null, null);

        verify(openMeteoClient, times(1)).fetch(
                "杭州市",
                new BigDecimal("120.1551"),
                new BigDecimal("30.2741")
        );
    }

    @Test
    void loggedInUserUsesSavedCoordinatesWhenRequestHasNoLocation() {
        CurrentUser.set(1L);
        User user = new User();
        user.setCity("杭州市");
        user.setLongitude(new BigDecimal("120.1551"));
        user.setLatitude(new BigDecimal("30.2741"));

        when(userMapper.selectById(1L)).thenReturn(user);
        when(openMeteoClient.fetch(
                "杭州市",
                new BigDecimal("120.1551"),
                new BigDecimal("30.2741")
        )).thenReturn(weather("杭州市"));

        WeatherResponse result = weatherService.getWeather(null, null, null);

        assertThat(result.city()).isEqualTo("杭州市");
    }

    @Test
    void incompleteCoordinatesAreRejected() {
        assertThatThrownBy(() -> weatherService.getWeather(
                null,
                new BigDecimal("120.1551"),
                null
        ))
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getCode()).isEqualTo(400));
    }

    @Test
    void externalWeatherFailureUsesRecentSuccessfulWeather() {
        BigDecimal longitude = new BigDecimal("120.1551");
        BigDecimal latitude = new BigDecimal("30.2741");
        WeatherResponse successfulWeather = weather("杭州市");
        lastSuccessfulWeatherCache.put("120.1551,30.2741", successfulWeather);
        when(openMeteoClient.fetch("杭州市", longitude, latitude))
                .thenThrow(new RuntimeException("天气网站连接失败"));

        WeatherResponse result = weatherService.getWeather("杭州市", longitude, latitude);

        assertThat(result.source()).isEqualTo("stale_cache");
        assertThat(result.updatedAt()).isEqualTo(successfulWeather.updatedAt());
    }

    @Test
    void expiredSuccessfulWeatherFallsBackToDefaultWeather() {
        BigDecimal longitude = new BigDecimal("120.1551");
        BigDecimal latitude = new BigDecimal("30.2741");
        WeatherResponse expiredWeather = new WeatherResponse(
                "杭州市", longitude, latitude, new BigDecimal("26.8"), 72,
                "多云", "mild", "open-meteo",
                NOW.minusMinutes(361)
        );
        lastSuccessfulWeatherCache.put("120.1551,30.2741", expiredWeather);
        when(openMeteoClient.fetch("杭州市", longitude, latitude))
                .thenThrow(new RuntimeException("天气网站连接失败"));

        WeatherResponse result = weatherService.getWeather("杭州市", longitude, latitude);

        assertThat(result.source()).isEqualTo("fallback");
        assertThat(result.temperature()).isEqualByComparingTo("22.0");
    }

    @Test
    void chatDoesNotUseDefaultCityOrProfileWhenGeocodingFails() {
        when(openMeteoClient.geocode("泉州")).thenThrow(new RuntimeException("offline"));
        assertThat(weatherService.getWeatherForChat("泉州", null, null)).isNull();
        verifyNoInteractions(userMapper);
        verify(openMeteoClient, never()).fetch(any(), any(), any());
    }

    @Test
    void chatAllowsExplicitBeijingAndReusesFreshCache() {
        var lon = new BigDecimal("116.4074");
        var lat = new BigDecimal("39.9042");
        var forecast = weather("北京市");
        when(openMeteoClient.fetch("北京市", lon, lat)).thenReturn(forecast);
        assertThat(weatherService.getWeatherForChat("北京市", lon, lat)).isEqualTo(forecast);
        assertThat(weatherService.getWeatherForChat("北京市", lon, lat)).isEqualTo(forecast);
        verify(openMeteoClient).fetch("北京市", lon, lat);
    }

    @Test
    void chatRejectsExpiredObservations() {
        var old = new WeatherResponse("泉州", BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, 50,
                "晴", "mild", "open-meteo", NOW.minusHours(2));
        when(openMeteoClient.fetch("泉州", BigDecimal.ONE, BigDecimal.TEN)).thenReturn(old);
        assertThat(weatherService.getWeatherForChat("泉州", BigDecimal.ONE, BigDecimal.TEN)).isNull();
    }

    @Test
    void chatAcceptsMeasuredWeatherAtTheCacheBoundary() {
        var lon = new BigDecimal("118.6");
        var lat = new BigDecimal("24.9");
        var atBoundary = weatherAt("泉州市", "open-meteo", NOW.minusMinutes(30));
        when(openMeteoClient.fetch("泉州市", lon, lat)).thenReturn(atBoundary);

        WeatherResponse result = weatherService.getWeatherForChat("泉州市", lon, lat);

        assertThat(result).isSameAs(atBoundary);
        assertThat(weatherService.isUsableForChat(result)).isTrue();
    }

    @Test
    void chatRejectsMeasuredWeatherJustOutsideTheCacheBoundary() {
        var lon = new BigDecimal("118.6");
        var lat = new BigDecimal("24.9");
        when(openMeteoClient.fetch("泉州市", lon, lat))
                .thenReturn(weatherAt("泉州市", "open-meteo", NOW.minusMinutes(30).minusNanos(1)));

        assertThat(weatherService.getWeatherForChat("泉州市", lon, lat)).isNull();
    }

    @Test
    void chatRejectsFallbackWhenUpstreamFails() {
        var lon = new BigDecimal("118.6");
        var lat = new BigDecimal("24.9");
        when(openMeteoClient.fetch("泉州市", lon, lat)).thenThrow(new RuntimeException("offline"));

        assertThat(weatherService.getWeatherForChat("泉州市", lon, lat)).isNull();
        assertThat(weatherService.getPublicWeather("泉州市", lon, lat).source()).isEqualTo("fallback");
    }

    @Test
    void chatRejectsStaleCacheWhenUpstreamFails() {
        var lon = new BigDecimal("118.6");
        var lat = new BigDecimal("24.9");
        lastSuccessfulWeatherCache.put("118.6,24.9", weather("泉州市"));
        when(openMeteoClient.fetch("泉州市", lon, lat)).thenThrow(new RuntimeException("offline"));

        assertThat(weatherService.getWeatherForChat("泉州市", lon, lat)).isNull();
        assertThat(weatherService.getPublicWeather("泉州市", lon, lat).source()).isEqualTo("stale_cache");
    }

    @Test
    void chatRejectsMeasuredWeatherMissingPromptFields() {
        var lon = new BigDecimal("118.6");
        var lat = new BigDecimal("24.9");
        var missingWeatherText = new WeatherResponse(
                "泉州市", lon, lat, new BigDecimal("26.8"), 72, " ", "mild", "open-meteo", NOW.minusMinutes(5));
        when(openMeteoClient.fetch("泉州市", lon, lat)).thenReturn(missingWeatherText);

        assertThat(weatherService.getWeatherForChat("泉州市", lon, lat)).isNull();
    }

    @Test
    void chatUsesCurrentCityNameForSharedCoordinatesWithoutMutatingCache() {
        var lon = new BigDecimal("118.6");
        var lat = new BigDecimal("24.9");
        var cached = weather("泉州市");
        when(openMeteoClient.fetch("泉州市", lon, lat)).thenReturn(cached);

        WeatherResponse first = weatherService.getWeatherForChat("泉州市", lon, lat);
        WeatherResponse second = weatherService.getWeatherForChat("厦门", lon, lat);

        assertThat(first.city()).isEqualTo("泉州市");
        assertThat(second.city()).isEqualTo("厦门");
        assertThat(second).isNotSameAs(first);
        assertThat(second.temperature()).isEqualByComparingTo(cached.temperature());
        assertThat(second.updatedAt()).isEqualTo(cached.updatedAt());
        assertThat(weatherCache.getIfPresent("118.6,24.9")).isSameAs(cached);
        assertThat(cached.city()).isEqualTo("泉州市");
        verify(openMeteoClient, times(1)).fetch("泉州市", lon, lat);
    }

    @Test
    void equivalentDecimalCoordinatesReuseFreshWeatherAndKeepTheRequestLabel() {
        var lon = new BigDecimal("118.6");
        var lat = new BigDecimal("24.9");
        var cached = weather("泉州市");
        when(openMeteoClient.fetch("泉州市", lon, lat)).thenReturn(cached);
        weatherService.getWeatherForChat("泉州市", lon, lat);

        var result = weatherService.getWeatherForChat("自选地点",
                new BigDecimal("118.6000"), new BigDecimal("24.9000"));

        assertThat(result).isNotNull();
        assertThat(result.city()).isEqualTo("自选地点");
        assertThat(result.temperature()).isEqualByComparingTo(cached.temperature());
        verify(openMeteoClient, times(1)).fetch(any(), any(), any());
    }

    @Test
    void equivalentDecimalCoordinatesReuseLastReadingWhenUpstreamFails() {
        var lon = new BigDecimal("118.6");
        var lat = new BigDecimal("24.9");
        when(openMeteoClient.fetch(eq("泉州市"), any(), any())).thenReturn(weather("泉州市"));
        weatherService.getPublicWeather("泉州市", lon, lat);
        weatherCache.invalidateAll();
        when(openMeteoClient.fetch(eq("自选地点"), any(), any())).thenThrow(new IllegalStateException("offline"));

        var result = weatherService.getPublicWeather("自选地点",
                new BigDecimal("118.6000"), new BigDecimal("24.9000"));

        assertThat(result.source()).isEqualTo("stale_cache");
        assertThat(result.city()).isEqualTo("自选地点");
        assertThat(result.updatedAt()).isEqualTo(NOW);
    }

    @Test
    void publicWeatherLabelsOldUpstreamDataAsStale() {
        var lon = new BigDecimal("118.6");
        var lat = new BigDecimal("24.9");
        when(openMeteoClient.fetch("泉州市", lon, lat))
                .thenReturn(weatherAt("泉州市", "open-meteo", NOW.minusHours(2)));

        var result = weatherService.getPublicWeather("泉州市", lon, lat);

        assertThat(result.source()).isEqualTo("stale_cache");
        assertThat(result.updatedAt()).isEqualTo(NOW.minusHours(2));
    }

    @Test
    void refreshesCachedWeatherWhenTheReadingItselfHasExpired() {
        var lon = new BigDecimal("118.6");
        var lat = new BigDecimal("24.9");
        var expired = weatherAt("泉州市", "open-meteo", NOW.minusMinutes(31));
        var current = weatherAt("泉州市", "open-meteo", NOW.minusMinutes(1));
        weatherCache.put("118.6,24.9", expired);
        when(openMeteoClient.fetch("泉州市", lon, lat)).thenReturn(current);

        assertThat(weatherService.getPublicWeather("泉州市", lon, lat).updatedAt())
                .isEqualTo(current.updatedAt());
    }

    @Test
    void publicWeatherIgnoresThreadIdentityEvenIfGeocodingFails() {
        CurrentUser.set(42L);
        when(openMeteoClient.geocode("未知")).thenThrow(new IllegalStateException("offline"));
        when(openMeteoClient.fetch(eq("北京市"), any(), any())).thenReturn(weather("北京市"));
        assertThat(weatherService.getPublicWeather("未知", null, null).city()).isEqualTo("北京市");
        assertThat(CurrentUser.idOrNull()).isEqualTo(42L);
        verifyNoInteractions(userMapper);
    }

    @Test
    void publicWeatherAcceptsExplicitCityAndCoordinatesAndChecksRanges() {
        CurrentUser.set(42L);
        var lon = new BigDecimal("120.1551");
        var lat = new BigDecimal("30.2741");
        when(openMeteoClient.geocode("杭州")).thenReturn(new GeoLocation("杭州市", lon, lat));
        when(openMeteoClient.fetch("杭州市", lon, lat)).thenReturn(weather("杭州市"));
        assertThat(weatherService.getPublicWeather("杭州", null, null).city()).isEqualTo("杭州市");
        assertThat(weatherService.getPublicWeather(null, lon, lat).city()).isEqualTo("当前位置");
        assertThatThrownBy(() -> weatherService.getPublicWeather(null, lon, null))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> weatherService.getPublicWeather(null, lon, BigDecimal.valueOf(91)))
                .isInstanceOf(BizException.class);
        verifyNoInteractions(userMapper);
    }

    @Test
    void cachedForecastNeverCarriesAnotherRequestsLocationLabel() {
        var lon = new BigDecimal("120.1551");
        var lat = new BigDecimal("30.2741");
        var a = new User();
        a.setCity("用户甲自定义地点");
        a.setLongitude(lon);
        a.setLatitude(lat);
        CurrentUser.set(42L);
        when(userMapper.selectById(42L)).thenReturn(a);
        when(openMeteoClient.fetch(a.getCity(), lon, lat)).thenReturn(weather(a.getCity()));
        assertThat(weatherService.getWeather(null, null, null).city()).isEqualTo(a.getCity());
        assertThat(weatherService.getPublicWeather("杭州", lon, lat).city()).isEqualTo("杭州");
        weatherCache.invalidateAll();
        when(openMeteoClient.fetch("杭州", lon, lat)).thenThrow(new IllegalStateException("offline"));
        var stale = weatherService.getPublicWeather("杭州", lon, lat);
        assertThat(stale.source()).isEqualTo("stale_cache");
        assertThat(stale.city()).isEqualTo("杭州");
        verify(userMapper, times(1)).selectById(42L);
    }

    @AfterEach
    void clearCurrentUser() {
        requests.close();
        CurrentUser.clear();
    }

    private WeatherResponse weather(String city) {
        return weatherAt(city, "open-meteo", NOW);
    }

    private WeatherResponse weatherAt(String city, String source, OffsetDateTime updatedAt) {
        return new WeatherResponse(
                city,
                new BigDecimal("北京市".equals(city) ? "116.4074" : "120.1551"),
                new BigDecimal("北京市".equals(city) ? "39.9042" : "30.2741"),
                new BigDecimal("26.8"),
                72,
                "多云",
                "mild",
                source,
                updatedAt
        );
    }
}
