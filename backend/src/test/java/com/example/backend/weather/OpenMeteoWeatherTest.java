package com.example.backend.weather;

import com.example.backend.mapper.UserMapper;
import com.example.backend.weather.client.OpenMeteoClient;
import com.example.backend.weather.vo.WeatherResponse;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OpenMeteoWeatherTest {
    private static final BigDecimal LONGITUDE = new BigDecimal("118.6");
    private static final BigDecimal LATITUDE = new BigDecimal("24.9");
    private final RestClient.Builder builder = RestClient.builder();
    private MockRestServiceServer server;
    private WeatherService service;
    private final WeatherRequests requests = new WeatherRequests();

    @AfterEach
    void closeRequests() {
        requests.close();
    }

    @BeforeEach
    void setUp() {
        server = MockRestServiceServer.bindTo(builder).build();
        Clock clock = Clock.fixed(Instant.parse("2026-01-01T04:00:00Z"), ZoneOffset.UTC);
        service = new WeatherService(new OpenMeteoClient(builder), new WeatherProperties(),
                mock(UserMapper.class), Caffeine.newBuilder().build(), Caffeine.newBuilder().build(), clock, requests);
    }

    @Test
    void returnsTheWeatherTimestampInTheRequestedTimeZone() {
        respondWith("\"time\": \"2026-01-01T11:45\",");

        WeatherResponse weather = service.getWeatherForChat("泉州", LONGITUDE, LATITUDE);

        assertThat(weather).isNotNull();
        assertThat(weather.updatedAt()).isEqualTo(OffsetDateTime.parse("2026-01-01T11:45:00+08:00"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"time\": \"2026-01-01T11:00\",",
            "\"time\": \"2026-01-01T12:15\",",
            "\"time\": \"bad timestamp\",",
            ""
    })
    void chatRejectsWeatherWithStaleFutureInvalidOrMissingTimestamp(String timeField) {
        respondWith(timeField);

        assertThat(service.getWeatherForChat("泉州", LONGITUDE, LATITUDE)).isNull();
        server.verify();
    }

    private void respondWith(String timeField) {
        server.expect(queryParam("timezone", "Asia/Shanghai")).andRespond(withSuccess("""
                {
                  "timezone": "Asia/Shanghai",
                  "utc_offset_seconds": 28800,
                  "current": {
                    %s
                    "interval": 900,
                    "temperature_2m": 24.5,
                    "relative_humidity_2m": 72,
                    "weather_code": 3
                  }
                }
                """.formatted(timeField), MediaType.APPLICATION_JSON));
    }
}
