package com.example.backend.recommend;

import com.example.backend.mapper.TeaMapper.HomeTea;
import com.example.backend.entity.Questionnaire;
import com.example.backend.analytics.region.RegionSnapshot;
import com.example.backend.analytics.service.TeaRecommendLogService;
import com.example.backend.mapper.AnalyticsPreferenceMapper;
import com.example.backend.mapper.TeaRecommendLogMapper;
import com.example.backend.security.CurrentUser;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RecommendServiceTest {

    @Test
    void validatesExclusionsBeforeQuery() {
        var values = RecommendController.parseExclusions(List.of("1,2", "2,3", ""));
        assertThat(RecommendService.normalizeExclusions(values)).containsExactly(1L, 2L, 3L);
        assertThat(RecommendController.parseExclusions(null)).isEmpty();
        assertThat(RecommendController.parseExclusions(List.of(""))).isEmpty();
        for (String invalid : List.of("-1", "0", "1,,2", "1.2", "a", "9223372036854775808")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    RecommendService.normalizeExclusions(RecommendController.parseExclusions(List.of(invalid))))
                    .isInstanceOf(com.example.backend.common.BizException.class);
        }
        var ids = java.util.stream.LongStream.rangeClosed(1, 101).boxed().toList();
        assertThat(RecommendService.normalizeExclusions(ids.subList(0, 100))).hasSize(100);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> RecommendService.normalizeExclusions(ids))
                .hasMessageContaining("重新开启一轮");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4})
    void logsOnlyVisibleCards(int count) {
        var mapper = mock(TeaMapper.class);
        var rows = java.util.stream.LongStream.rangeClosed(1, count)
                .mapToObj(id -> tea(id, "白牡丹", "白茶", null)).toList();
        when(mapper.selectHomeTea(isNull(), any(), any(), any(), any(), any(), eq(false), eq(List.of(8L))))
                .thenReturn(rows);
        var response = new RecommendService(mock(WeatherService.class), mapper,
                mock(QuestionnaireMapper.class), new ObjectMapper())
                .recommend("泉州市", null, null, List.of(8L, 8L));
        assertThat(response.hasMore()).isEqualTo(count == 4);
        assertThat(response.recommendations()).extracting(RecommendationVO::teaId)
                .containsExactlyElementsOf(rows.stream().limit(3).map(HomeTea::getId).toList());
        var prefs = mock(AnalyticsPreferenceMapper.class);
        var logs = mock(TeaRecommendLogMapper.class);
        when(prefs.lockEnabled(42L)).thenReturn(1);
        when(logs.findLogId(any())).thenReturn(11L);
        var saved = new TeaRecommendLogService(logs, prefs)
                .saveRecommendations(42L, RegionSnapshot.unknown(), response);
        assertThat(saved.hasMore()).isEqualTo(response.hasMore());
        verify(logs, org.mockito.Mockito.times(Math.min(3, count))).upsert(any());
    }

    @Test
    void rendersExclusionBeforeRanking() {
        var config = new org.apache.ibatis.session.Configuration();
        config.addMapper(TeaMapper.class);
        var statement = config.getMappedStatement(TeaMapper.class.getName() + ".selectHomeTea");
        var sql = statement.getBoundSql(java.util.Map.of("excludeTeaIds", List.of(7L, 9L))).getSql();
        assertThat(sql).containsSubsequence("f.feedback <> -1", "t.id NOT IN", "?", "?",
                "ORDER BY rank_score DESC, r.id ASC", "LIMIT 4");
        assertThat(statement.getBoundSql(java.util.Map.of("excludeTeaIds", List.of())).getSql())
                .doesNotContain("NOT IN");
    }


    @Test
    void explainsDifferentTeasUnderTheSameWeatherUsingCatalogData() {
        WeatherService weather = mock(WeatherService.class);
        TeaMapper teas = mock(TeaMapper.class);
        when(weather.getWeather(any(), any(), any())).thenReturn(weather());
        useRealWeatherRule(weather);
        HomeTea first = tea(1L, "铁观音", "青茶", null);
        first.setFlavorTags("[\"花香\",\"清香\",\"清香\"]");
        first.setWeatherPoints(10);
        first.setFeedback(1);
        first.setBrewTemp(95);
        first.setBrewTime(30);
        HomeTea second = tea(2L, "白牡丹", "白茶", null);
        second.setFlavorTags("invalid");
        second.setBrewTemp(90);
        when(teas.selectHomeTea(any(), any(), any(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(List.of(first, second));
        var rows = new RecommendService(weather, teas, mock(QuestionnaireMapper.class), new ObjectMapper())
                .recommend("泉州市", null, null).recommendations();
        assertThat(rows.get(0).reasonTags()).containsExactly("WEATHER_MATCH");
        assertThat(rows.get(0).reason()).doesNotContain("感兴趣");
        assertThat(rows.get(1).reasonTags()).isEmpty();
        assertThat(rows.get(1).flavorTags()).isEmpty();
        assertThat(rows.get(0).reason()).contains("花香、清香", "95℃", "30秒", "青茶").doesNotContain("清香、清香");
        assertThat(rows.get(1).reason()).contains("90℃", "白茶").doesNotContain("invalid", "花香");
    }

    @Test
    void returnsTheTeaImageStoredInTheDatabase() {
        WeatherService weatherService = mock(WeatherService.class);
        TeaMapper teaMapper = mock(TeaMapper.class);
        QuestionnaireMapper questionnaireMapper = mock(QuestionnaireMapper.class);
        HomeTea tea = tea(1L, "铁观音", "青茶", "/uploads/admin/tea/tieguanyin.png");
        when(weatherService.getWeather(any(), any(), any())).thenReturn(weather());
        useRealWeatherRule(weatherService);
        when(teaMapper.selectHomeTea(any(), any(), any(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(List.of(tea));

        RecommendService service = new RecommendService(
                weatherService, teaMapper, questionnaireMapper, new ObjectMapper());

        var response = service.recommend("泉州市", null, null);
        RecommendationVO recommendation = response.recommendations().get(0);

        assertThat(response.weatherReliable()).isTrue();
        assertThat(recommendation).extracting("imageUrl")
                .isEqualTo("/uploads/admin/tea/tieguanyin.png");
        assertThat(recommendation.reason()).contains("今天泉州市 23.0°C、湿度 61%", "天气温和");
        verify(teaMapper).selectHomeTea(isNull(), eq("mild"), any(), any(), any(), any(), anyBoolean(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"fallback", "stale_cache"})
    void keepsDegradedWeatherForDisplayButDoesNotCallItMeasuredInReason(String source) {
        WeatherService weatherService = mock(WeatherService.class);
        TeaMapper teaMapper = mock(TeaMapper.class);
        QuestionnaireMapper questionnaireMapper = mock(QuestionnaireMapper.class);
        HomeTea tea = tea(1L, "铁观音", "青茶", "/uploads/admin/tea/tieguanyin.png");
        when(weatherService.getWeather(any(), any(), any())).thenReturn(weather(source));
        useRealWeatherRule(weatherService);
        when(teaMapper.selectHomeTea(any(), any(), any(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(List.of(tea));
        RecommendService service = new RecommendService(
                weatherService, teaMapper, questionnaireMapper, new ObjectMapper());

        var response = service.recommend("泉州市", null, null);

        assertThat(response.recommendations().get(0).score()).isZero();
        verify(teaMapper).selectHomeTea(isNull(), isNull(), any(), any(), any(), any(), anyBoolean(), any());
        assertThat(response.weather()).isNotNull();
        assertThat(response.weather().source()).isEqualTo(source);
        assertThat(response.weatherReliable()).isFalse();
        assertThat(response.recommendations().get(0).reasonTags()).isEmpty();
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
        HomeTea tea = tea(1L, "铁观音", "青茶", "/uploads/admin/tea/tieguanyin.png");
        when(weatherService.getWeather(any(), any(), any())).thenThrow(new IllegalStateException("weather down"));
        when(teaMapper.selectHomeTea(any(), any(), any(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(List.of(tea));
        RecommendService service = new RecommendService(
                weatherService, teaMapper, questionnaireMapper, new ObjectMapper());

        var response = service.recommend("泉州市", null, null);

        assertThat(response.weather()).isNull();
        assertThat(response.weatherReliable()).isFalse();
        assertThat(response.recommendations().get(0).reasonTags()).isEmpty();
        assertThat(response.recommendations()).hasSize(1);
        assertThat(response.recommendations().get(0).reason())
                .contains("暂未获取到可靠天气")
                .doesNotContain("今天", "23.0", "61%", "°C", "湿度");
    }

    @Test
    void showsPositiveFeedbackAndUsesDatabaseScoreWithoutQuestionnaire() {
        var mapper = mock(TeaMapper.class);
        var tea = tea(1L, "白牡丹", "白茶", null);
        tea.setRankScore(10);
        tea.setFeedback(1);
        when(mapper.selectHomeTea(eq(42L), isNull(), any(), any(), any(), any(), anyBoolean(), any()))
                .thenReturn(List.of(tea));
        CurrentUser.set(42L);
        try {
            var service = new RecommendService(mock(WeatherService.class), mapper,
                    mock(QuestionnaireMapper.class), new ObjectMapper());
            var row = service.recommend("泉州市", null, null).recommendations().get(0);
            assertThat(row.reasonTags()).containsExactly("POSITIVE_FEEDBACK");
            assertThat(row.score()).isEqualTo(10);
            assertThat(row.reason()).contains("感兴趣");
        } finally {
            CurrentUser.clear();
        }
    }

    @Test
    void usesQueryContributionsAndPreservesDetailsWhenLogging() {
        var weather = mock(WeatherService.class);
        when(weather.getWeather(any(), any(), any())).thenReturn(weather());
        useRealWeatherRule(weather);
        var questions = mock(QuestionnaireMapper.class);
        var q = new Questionnaire();
        q.setPurpose(4);
        q.setFlavorPreference(0);
        q.setStrengthPreference(0);
        q.setInsomnia(0);
        when(questions.selectOne(any())).thenReturn(q);
        var teas = mock(TeaMapper.class);
        var row = tea(1L, "白牡丹", "白茶", null);
        row.setBrewTemp(85);
        row.setBrewTime(30);
        row.setFlavorTags("[\"清淡鲜爽\",null,\"清淡鲜爽\"]");
        row.setFlavorPoints(20);
        row.setStrengthPoints(10);
        row.setPurposePoints(25);
        row.setFeedback(1);
        row.setWeatherPoints(10);
        row.setRankScore(75);
        when(teas.selectHomeTea(eq(42L), eq("mild"), eq("放松"), eq("清淡鲜爽"), eq("清淡"), isNull(), anyBoolean(), any()))
                .thenReturn(List.of(row));
        CurrentUser.set(42L);
        try {
            var response = new RecommendService(weather, teas, questions, new ObjectMapper())
                    .recommend("泉州市", null, null);
            var item = response.recommendations().get(0);
            assertThat(item.reasonTags()).containsExactly("POSITIVE_FEEDBACK", "FLAVOR_MATCH",
                    "WEATHER_MATCH", "STRENGTH_MATCH", "PURPOSE_MATCH");
            assertThat(item.reasonDetails().stream().map(d -> d.code()).toList()).isEqualTo(item.reasonTags());
            assertThat(item.flavorTags()).containsExactly("清淡鲜爽");
            assertThat(item.brewTemp()).isEqualTo(85);
            assertThat(item.brewTime()).isEqualTo(30);
            var logs = mock(TeaRecommendLogMapper.class);
            var prefs = mock(AnalyticsPreferenceMapper.class);
            var service = new TeaRecommendLogService(logs, prefs);
            when(prefs.lockEnabled(42L)).thenReturn(0, 1);
            when(logs.findLogId(any())).thenReturn(123L);
            assertThat(service.saveRecommendations(42L, RegionSnapshot.unknown(), response)).isSameAs(response);
            var saved = service.saveRecommendations(42L, RegionSnapshot.unknown(), response).recommendations().get(0);
            assertThat(saved.recommendLogId()).isEqualTo("123");
            assertThat(saved).usingRecursiveComparison().ignoringFields("recommendLogId").isEqualTo(item);
        } finally {
            CurrentUser.clear();
        }
    }

    @Test
    void ignoresOnlyMissingAndObsoleteQuestionnaireAnswers() {
        var q = new Questionnaire();
        q.setPurpose(999);
        q.setFlavorPreference(0);
        var questions = mock(QuestionnaireMapper.class);
        when(questions.selectOne(any())).thenReturn(q);
        var teas = mock(TeaMapper.class);
        var row = tea(1L, "白牡丹", "白茶", null);
        row.setFlavorPoints(20);
        row.setRankScore(20);
        when(teas.selectHomeTea(eq(42L), isNull(), isNull(), eq("清淡鲜爽"), isNull(), isNull(), eq(false), any()))
                .thenReturn(List.of(row));
        CurrentUser.set(42L);
        try {
            var response = new RecommendService(mock(WeatherService.class), teas, questions, new ObjectMapper())
                    .recommend("泉州市", null, null);
            assertThat(response.recommendations().get(0).reasonTags()).containsExactly("FLAVOR_MATCH");
        } finally {
            CurrentUser.clear();
        }
    }

    @Test
    void ignoresInvalidParametersAndUnscoredPreferences() {
        var row = tea(1L, "白牡丹", "白茶", null);
        row.setFlavorTags("[\"清淡鲜爽\"]");
        row.setBrewTemp(101);
        row.setBrewTime(0);
        row.setWeatherPoints(10);
        var item = new RecommendationReasonBuilder(new ObjectMapper(), true, null, "清淡鲜爽", null, null)
                .build(row);
        assertThat(item.reasonDetails()).isEmpty();
        assertThat(item.brewTemp()).isNull();
        assertThat(item.brewTime()).isNull();
    }

    private HomeTea tea(Long id, String name, String category, String imageUrl) {
        HomeTea tea = new HomeTea();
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
