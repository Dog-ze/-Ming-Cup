package com.example.backend.recommend;

import com.example.backend.entity.Tea;
import com.example.backend.mapper.QuestionnaireMapper;
import com.example.backend.mapper.TeaMapper;
import com.example.backend.recommend.vo.RecommendationVO;
import com.example.backend.weather.WeatherService;
import com.example.backend.weather.WeatherValidity;
import com.example.backend.weather.vo.WeatherResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RecommendServiceTest {

    @Test
    void explainsDifferentTeasUnderTheSameWeatherUsingCatalogData() {
        WeatherService weather = mock(WeatherService.class);
        TeaMapper teas = mock(TeaMapper.class);
        when(weather.getWeather(any(), any(), any())).thenReturn(weather());
        useRealWeatherRule(weather);
        Tea first = tea(1L, "铁观音", "青茶", null);
        first.setFlavorTags("[\"花香\",\"清香\",\"清香\"]");
        first.setBrewTemp(95);
        first.setBrewTime(30);
        Tea second = tea(2L, "白牡丹", "白茶", null);
        second.setFlavorTags("invalid");
        second.setBrewTemp(90);
        when(teas.selectTopRankedEnabledTea(any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(List.of(first, second));
        var rows = new RecommendService(weather, teas, mock(QuestionnaireMapper.class), new ObjectMapper())
                .recommend("泉州市", null, null).recommendations();
        assertThat(rows.get(0).reason()).contains("花香、清香", "95℃", "30秒", "青茶").doesNotContain("清香、清香");
        assertThat(rows.get(1).reason()).contains("90℃", "白茶").doesNotContain("invalid", "花香");
    }

    @Test
    void returnsTheTeaImageStoredInTheDatabase() {
        WeatherService weatherService = mock(WeatherService.class);
        TeaMapper teaMapper = mock(TeaMapper.class);
        QuestionnaireMapper questionnaireMapper = mock(QuestionnaireMapper.class);
        Tea tea = tea(1L, "铁观音", "青茶", "/uploads/admin/tea/tieguanyin.png");
        when(weatherService.getWeather(any(), any(), any())).thenReturn(weather());
        useRealWeatherRule(weatherService);
        when(teaMapper.selectTopRankedEnabledTea(any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(List.of(tea));

        RecommendService service = new RecommendService(
                weatherService, teaMapper, questionnaireMapper, new ObjectMapper());

        var response = service.recommend("泉州市", null, null);
        RecommendationVO recommendation = response.recommendations().get(0);

        assertThat(response.weatherReliable()).isTrue();
        assertThat(recommendation).extracting("imageUrl")
                .isEqualTo("/uploads/admin/tea/tieguanyin.png");
        assertThat(recommendation.reason()).contains("今天泉州市 23.0°C、湿度 61%", "天气温和");
        verify(teaMapper).selectTopRankedEnabledTea(any(), any(), any(), any(), any(), anyBoolean());
    }

    @ParameterizedTest
    @ValueSource(strings = {"fallback", "stale_cache"})
    void keepsDegradedWeatherForDisplayButDoesNotCallItMeasuredInReason(String source) {
        WeatherService weatherService = mock(WeatherService.class);
        TeaMapper teaMapper = mock(TeaMapper.class);
        QuestionnaireMapper questionnaireMapper = mock(QuestionnaireMapper.class);
        Tea tea = tea(1L, "铁观音", "青茶", "/uploads/admin/tea/tieguanyin.png");
        when(weatherService.getWeather(any(), any(), any())).thenReturn(weather(source));
        useRealWeatherRule(weatherService);
        when(teaMapper.selectTopRankedEnabledTea(any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(List.of(tea));
        RecommendService service = new RecommendService(
                weatherService, teaMapper, questionnaireMapper, new ObjectMapper());

        var response = service.recommend("泉州市", null, null);

        assertThat(response.weather()).isNotNull();
        assertThat(response.weather().source()).isEqualTo(source);
        assertThat(response.weatherReliable()).isFalse();
        assertThat(response.recommendations()).hasSize(1);
        assertThat(response.recommendations().get(0).reason())
                .contains("暂未获取到可靠天气")
                .doesNotContain("今天", "23.0", "61%", "°C", "湿度");
    }

    @Test
    void weatherFailureStillReturnsRecommendationsWithoutWeatherClaim() {
        WeatherService weatherService = mock(WeatherService.class);
        TeaMapper teaMapper = mock(TeaMapper.class);
        QuestionnaireMapper questionnaireMapper = mock(QuestionnaireMapper.class);
        Tea tea = tea(1L, "铁观音", "青茶", "/uploads/admin/tea/tieguanyin.png");
        when(weatherService.getWeather(any(), any(), any())).thenThrow(new IllegalStateException("weather down"));
        when(teaMapper.selectTopRankedEnabledTea(any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(List.of(tea));
        RecommendService service = new RecommendService(
                weatherService, teaMapper, questionnaireMapper, new ObjectMapper());

        var response = service.recommend("泉州市", null, null);

        assertThat(response.weather()).isNull();
        assertThat(response.weatherReliable()).isFalse();
        assertThat(response.recommendations()).hasSize(1);
        assertThat(response.recommendations().get(0).reason())
                .contains("暂未获取到可靠天气")
                .doesNotContain("今天", "23.0", "61%", "°C", "湿度");
    }

    private Tea tea(Long id, String name, String category, String imageUrl) {
        Tea tea = new Tea();
        tea.setId(id);
        tea.setName(name);
        tea.setCategory(category);
        tea.setEnabled(1);
        tea.setCaffeine("低");
        tea.setFlavorTags("[]");
        tea.setEffectTags("[]");
        tea.setSuitableStrength("淡");
        tea.setImageUrl(imageUrl);
        return tea;
    }

    private WeatherResponse weather() {
        return weather("open-meteo");
    }

    private WeatherResponse weather(String source) {
        return new WeatherResponse(
                "泉州市", new BigDecimal("118.6"), new BigDecimal("24.9"),
                new BigDecimal("23.0"), 61, "晴", "mild", source,
                OffsetDateTime.now(ZoneOffset.ofHours(8))
        );
    }

    private void useRealWeatherRule(WeatherService weatherService) {
        when(weatherService.isUsableForChat(any())).thenAnswer(invocation -> {
            WeatherResponse weather = invocation.getArgument(0);
            return WeatherValidity.isReliableForChat(weather, 30, OffsetDateTime.now(ZoneOffset.ofHours(8)));
        });
    }
}
