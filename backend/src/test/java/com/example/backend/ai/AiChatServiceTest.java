package com.example.backend.ai;

import com.example.backend.ai.dto.AiChatRequest;
import com.example.backend.ai.settlement.AiChatRefundService;
import com.example.backend.ai.settlement.AiChatSettlementService;
import com.example.backend.ai.vo.AiChatBrewCard;
import com.example.backend.ai.vo.AiChatResult;
import com.example.backend.ai.vo.AiChatTeaCard;
import com.example.backend.ai.TeaQuestionClassifier.Turn;
import com.example.backend.config.HttpClientConfig;
import com.example.backend.point.PointService;
import com.example.backend.common.BizException;
import com.example.backend.entity.Questionnaire;
import com.example.backend.entity.Tea;
import com.example.backend.enums.AiQuestionStatus;
import com.example.backend.mapper.AiQuestionLogMapper;
import com.example.backend.mapper.QuestionnaireMapper;
import com.example.backend.mapper.TeaMapper;
import com.example.backend.mapper.TeaRecordMapper;
import com.example.backend.mapper.TeaRecommendFeedbackMapper;
import com.example.backend.entity.TeaRecord;
import com.example.backend.weather.WeatherService;
import com.example.backend.weather.WeatherProperties;
import com.example.backend.weather.WeatherValidity;
import com.example.backend.weather.vo.WeatherResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.example.backend.ai.TeaQuestionClassifier.Intent.BREW_GUIDE;
import static com.example.backend.ai.TeaQuestionClassifier.Intent.RECOMMEND;
import static com.example.backend.ai.TeaQuestionClassifier.Role.assistant;
import static com.example.backend.ai.TeaQuestionClassifier.Role.user;
import static com.example.backend.ai.TeaQuestionClassifier.Scope.IN_SCOPE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiChatServiceTest {
    private final TeaMapper teaMapper = mock(TeaMapper.class);
    private final TeaRecordMapper teaRecordMapper = mock(TeaRecordMapper.class);
    private final TeaRecommendFeedbackMapper feedbackMapper = mock(TeaRecommendFeedbackMapper.class);
    private final QuestionnaireMapper questionnaireMapper = mock(QuestionnaireMapper.class);
    private final WeatherService weatherService = mock(WeatherService.class);
    private final AiAnswerSourceBuilder answerSourceBuilder = new AiAnswerSourceBuilder(weatherService);
    private final DeepSeekClient deepSeekClient = mock(DeepSeekClient.class);
    private final AiBrewGuideRateLimiter rateLimiter = mock(AiBrewGuideRateLimiter.class);
    private static final long SETTLEMENT_ID = 101L;
    private static final String ATTEMPT_TOKEN = "attempt-token";
    private final AiChatSettlementService settlements = mock(AiChatSettlementService.class);
    private final AiChatRefundService refunds = mock(AiChatRefundService.class);
    private final TeaQuestionClassifier classifier = mock(TeaQuestionClassifier.class);
    private final JsonMapper mapper = new JsonMapper();
    private final AiProperties properties = new AiProperties();
    private final AiChatRetry retry = new AiChatRetry(properties);
    private final AiQuestionLogService questionLogs = mock(AiQuestionLogService.class);
    private final AiQuestionLogService.Ticket ticket = new AiQuestionLogService.Ticket("test", System.nanoTime());
    private final AiChatService service = new AiChatService(teaMapper, questionnaireMapper, weatherService, answerSourceBuilder,
            deepSeekClient, rateLimiter, settlements, refunds, properties, classifier, mapper, retry, questionLogs, teaRecordMapper, feedbackMapper);

    private AiChatRequest continuationRequest(String message, List<Long> excludedIds) {
        return new AiChatRequest(message, "泉州市", null, null, "continuation-test", List.of(),
                true, true, true, true, false, excludedIds);
    }

    @Test void ordinaryRecommendationUsesFeedbackEvenWithoutRatingsAndFavorites() {
        var request = sourceRequest("今天适合喝什么茶？", false);
        Tea tea = cardTea(3L, "金骏眉");
        stubRecommendation(request.message(), List.of(tea), "推荐金骏眉。", selection("3"));
        when(feedbackMapper.hasFeedback(8L)).thenReturn(true);
        when(teaMapper.selectAiPersonalizedTea(eq(8L), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(List.of(tea));
        var row = new TeaRecommendFeedbackMapper.FeedbackRow();
        row.setTeaId(3L); row.setFeedback(1);
        when(feedbackMapper.findFeedback(8L, List.of(3L))).thenReturn(List.of(row));
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.sources()).contains(AiAnswerSource.USER_RECOMMEND_FEEDBACK)
                .doesNotContain(AiAnswerSource.USER_FAVORITES, AiAnswerSource.USER_TEA_RECORDS);
        verify(deepSeekClient).stream(contains("用户推荐反馈规则"), argThat(prompt ->
                prompt.contains("\"teaId\":3") && prompt.contains("\"feedback\":1")), anyInt(), any());
    }

    @Test void ordinaryRecommendationUsesRatingsEvenWithoutFavorites() {
        var request = sourceRequest("今天适合喝什么茶？", false);
        Tea tea = cardTea(3L, "金骏眉");
        tea.setCategory("红茶");
        TeaRecord record = new TeaRecord();
        record.setTeaName("祁门红茶");
        record.setCategory("红茶");
        record.setRating(5);
        record.setComment("private-comment");
        when(teaRecordMapper.findLatestRatingsForAi(8L)).thenReturn(List.of(record));
        stubRecommendation(request.message(), List.of(tea), "推荐金骏眉。", selection("3"));
        when(teaMapper.selectAiPersonalizedTea(eq(8L), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(List.of(tea));
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.sources()).contains(AiAnswerSource.USER_TEA_RECORDS).doesNotContain(AiAnswerSource.USER_FAVORITES);
        verify(deepSeekClient).stream(contains("品茶评分参考规则"), argThat(prompt ->
                prompt.contains("\"likedCategory\":true") && !prompt.contains("private-comment")
                        && !prompt.contains("祁门红茶")), anyInt(), any());
        verify(teaRecordMapper).findLatestRatingsForAi(8L);
    }

    @Test void namedRecommendationExcludesDislikedTeaFromItsPromptTextAndCards() {
        var request = sourceRequest("推荐龙井或碧螺春", false);
        stubRecommendation(request.message(), List.of(), selection("1,2"));
        when(feedbackMapper.findDislikedTeaIds(8L)).thenReturn(List.of(1L));
        when(teaMapper.findEnabledNamesInQuestion(request.message()))
                .thenReturn(List.of(cardTea(1L, "龙井"), cardTea(2L, "碧螺春")));

        var text = new StringBuilder();
        var result = service.stream(8L, request, text::append, System.nanoTime());

        assertThat(text.toString()).contains("碧螺春").doesNotContain("龙井");
        assertThat(result.recommendCards()).extracting(AiChatTeaCard::teaId).containsExactly(2L);
        assertThat(result.sources()).contains(AiAnswerSource.USER_RECOMMEND_FEEDBACK);
        verify(deepSeekClient).stream(contains("选择器"), argThat(prompt ->
                prompt.contains("\"2\":\"碧螺春\"") && !prompt.contains("\"1\":\"龙井\"")), anyInt(), any());
    }

    @Test void ordinaryRecommendationDoesNotAskTheModelWhenEveryNamedTeaIsDisliked() {
        var request = sourceRequest("推荐龙井", false);
        stubRecommendation(request.message(), List.of(), selection("1"));
        when(feedbackMapper.findDislikedTeaIds(8L)).thenReturn(List.of(1L));
        when(teaMapper.findEnabledNamesInQuestion(request.message())).thenReturn(List.of(cardTea(1L, "龙井")));

        var text = new StringBuilder();
        var result = service.stream(8L, request, text::append, System.nanoTime());

        assertThat(text.toString()).contains("没有符合条件");
        assertThat(result.recommendCards()).isEmpty();
        verify(deepSeekClient, never()).stream(any(), any(), anyInt(), any());
    }

    @Test void continuationUsesOnlyActualRatingReason() {
        var request = continuationRequest("换成红茶呢？", List.of());
        stubContinuation(request, FavoriteMode.NONE, RecommendationAction.REFINE, "红茶", null);
        Tea tea = cardTea(3L, "金骏眉");
        tea.setCategory("红茶");
        TeaRecord record = new TeaRecord();
        record.setTeaName("金骏眉"); record.setCategory("红茶"); record.setRating(5);
        when(teaRecordMapper.findLatestRatingsForAi(8L)).thenReturn(List.of(record));
        when(teaMapper.selectAiContinuationTea(any(), any(), any(), any(), any(), any(),
                anyBoolean(), any(), any(), any(), any(), any(), anyBoolean())).thenReturn(List.of(tea));
        publishAnswer(selection("3"));
        var text = new StringBuilder();
        var result = service.stream(8L, request, text::append, System.nanoTime());
        assertThat(result.sources()).contains(AiAnswerSource.USER_TEA_RECORDS);
        assertThat(text.toString()).contains("最近给这款茶评了5星");
    }

    private void stubContinuation(AiChatRequest request, FavoriteMode mode, RecommendationAction action,
                                  String category, String strength) {
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(IN_SCOPE,
                RECOMMEND, null, request.message(), 1, mode, action, category, strength));
    }

    @Test void alternativeRecommendationExcludesPreviousTeaInBodyAndCards() {
        var request = continuationRequest("还有其他的吗？", List.of(1L, 1L));
        stubContinuation(request, FavoriteMode.NONE, RecommendationAction.ALTERNATIVE, null, null);
        when(teaMapper.selectAiContinuationTea(eq(8L), eq("NONE"), eq(List.of(1L)), any(), any(), any(),
                anyBoolean(), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(List.of(cardTea(1L, "龙井"), cardTea(2L, "白牡丹")));
        publishAnswer("推荐旧茶龙井。", selection("1,2"));
        var text = new StringBuilder();
        var result = service.stream(8L, request, text::append, System.nanoTime());
        assertThat(result.recommendCards()).extracting(AiChatTeaCard::name).containsExactly("白牡丹");
        assertThat(text.toString()).contains("白牡丹").doesNotContain("龙井");
    }

    @Test void continuationCombinesFavoriteCategoryStrengthAndExclusions() {
        var request = continuationRequest("换成清淡红茶呢？", List.of(1L, 2L));
        stubContinuation(request, FavoriteMode.EXCLUDE_EVER, RecommendationAction.ALTERNATIVE, "红茶", "清淡");
        Tea red = cardTea(3L, "祁门红茶");
        red.setCategory("红茶"); red.setSuitableStrength("清淡");
        Tea wrong = cardTea(4L, "绿茶");
        when(teaMapper.selectAiContinuationTea(eq(8L), eq("EXCLUDE_EVER"), eq(List.of(1L, 2L)), any(), eq("红茶"), eq("清淡"),
                anyBoolean(), any(), any(), any(), any(), any(), anyBoolean())).thenReturn(List.of(wrong, red));
        publishAnswer(selection("4,3"));
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.recommendCards()).extracting(AiChatTeaCard::name).containsExactly("祁门红茶");
        assertThat(result.sources()).contains(AiAnswerSource.USER_FAVORITES);
    }

    @Test void alternativeEmptyDoesNotRelaxRestrictions() {
        var request = continuationRequest("还有其他的吗？", List.of(1L, 2L));
        stubContinuation(request, FavoriteMode.NONE, RecommendationAction.ALTERNATIVE, null, null);
        when(teaMapper.selectAiContinuationTea(any(), any(), any(), any(), any(), any(), anyBoolean(),
                any(), any(), any(), any(), any(), anyBoolean())).thenReturn(List.of());
        var text = new StringBuilder();
        var result = service.stream(8L, request, text::append, System.nanoTime());
        assertThat(result.recommendCards()).isEmpty();
        assertThat(text.toString()).contains("没有符合这些条件的其他茶叶");
        verifyNoInteractions(deepSeekClient);
    }

    @Test void refineDoesNotAutomaticallyExcludePreviousTeas() {
        var request = continuationRequest("清淡一点", List.of(1L));
        stubContinuation(request, FavoriteMode.NONE, RecommendationAction.REFINE, null, "清淡");
        Tea tea = cardTea(1L, "龙井"); tea.setSuitableStrength("清淡");
        when(teaMapper.selectAiContinuationTea(eq(8L), eq("NONE"), eq(List.of()), any(), any(), eq("清淡"),
                anyBoolean(), any(), any(), any(), any(), any(), anyBoolean())).thenReturn(List.of(tea));
        publishAnswer(selection("1"));
        assertThat(service.stream(8L, request, ignored -> {}, System.nanoTime()).recommendCards())
                .extracting(AiChatTeaCard::name).containsExactly("龙井");
    }

    @Test void alternativeWithNoPreviousCardsPromptsInsteadOfPretendingToDeduplicate() {
        var request = continuationRequest("还有其他的吗？", List.of());
        stubContinuation(request, FavoriteMode.NONE, RecommendationAction.ALTERNATIVE, null, null);
        var text = new StringBuilder();
        service.stream(8L, request, text::append, System.nanoTime());
        assertThat(text.toString()).contains("无法确认之前推荐过的茶叶");
        verifyNoInteractions(deepSeekClient);
    }

    @Test void allInvalidContinuationIdsRefundPoints() {
        var request = continuationRequest("还有其他的吗？", List.of(1L));
        stubContinuation(request, FavoriteMode.NONE, RecommendationAction.ALTERNATIVE, null, null);
        when(teaMapper.selectAiContinuationTea(any(), any(), any(), any(), any(), any(), anyBoolean(),
                any(), any(), any(), any(), any(), anyBoolean())).thenReturn(List.of(cardTea(2L, "白牡丹")));
        publishAnswer(selection("1,99"));
        assertThatThrownBy(() -> service.stream(8L, request, ignored -> {}, System.nanoTime())).isInstanceOf(DeepSeekException.class);
        verify(refunds).refundNow(SETTLEMENT_ID);
    }

    @Test void ordinaryRecommendationUsesFavoritePreference() {
        var request = sourceRequest("今天适合喝什么茶？", false);
        Tea saved = cardTea(2L, "白牡丹");
        saved.setCategory("白茶");
        saved.setFlavorTags("[\"清香\",\"甜润\"]");
        Tea recommended = cardTea(3L, "白毫银针");
        recommended.setCategory("白茶");
        stubRecommendation(request.message(), List.of(recommended), "推荐白毫银针。", selection("3"));
        when(teaMapper.findCurrentFavoritesForAi(8L)).thenReturn(List.of(saved));
        when(teaMapper.selectAiPersonalizedTea(eq(8L), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(List.of(recommended));
        var text = new StringBuilder();
        var result = service.stream(8L, request, text::append, System.nanoTime());
        assertThat(text.toString()).contains("白毫银针");
        assertThat(result.sources()).contains(AiAnswerSource.USER_FAVORITES);
        assertThat(result.recommendCards()).extracting(AiChatTeaCard::name).containsExactly("白毫银针");
        verify(teaMapper).findCurrentFavoritesForAi(8L);
        verify(teaMapper, never()).selectTopRankedEnabledTea(any(), any(), any(), any(), any(), anyBoolean());
        verify(deepSeekClient).stream(contains("收藏偏好推荐规则"), argThat(prompt ->
                prompt.contains("近期收藏偏好") && prompt.contains("\"白茶\":1")
                        && prompt.contains("\"清香\":1") && !prompt.contains("白牡丹")), anyInt(), any());
    }

    @Test void ordinaryRecommendationWithoutFavoritesKeepsOldLogic() {
        var request = sourceRequest("推荐一款茶", false);
        stubRecommendation(request.message(), List.of(cardTea(1L, "龙井")), "推荐龙井。", selection("1"));
        when(teaMapper.findCurrentFavoritesForAi(8L)).thenReturn(List.of());
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.sources()).doesNotContain(AiAnswerSource.USER_FAVORITES);
        assertThat(result.recommendCards()).extracting(AiChatTeaCard::name).containsExactly("龙井");
        verify(teaMapper).selectTopRankedEnabledTea(any(), any(), any(), any(), any(), anyBoolean());
        verify(teaMapper, never()).selectAiPersonalizedTea(any(), any(), any(), any(), any(), any(), anyBoolean());
    }

    @Test void teaKnowledgeQuestionDoesNotQueryFavorites() {
        var request = sourceRequest("龙井属于什么茶？", false);
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(IN_SCOPE,
                TeaQuestionClassifier.Intent.TEA_INFO, "龙井", request.message()));
        when(teaMapper.findEnabledByNameFragment("龙井")).thenReturn(List.of(cardTea(1L, "龙井")));
        publishAnswer("龙井属于绿茶。");
        var text = new StringBuilder();
        service.stream(8L, request, text::append, System.nanoTime());
        assertThat(text.toString()).contains("绿茶");
        verify(teaMapper, never()).findCurrentFavoritesForAi(any());
    }

    @Test void disabledFavoriteDoesNotAffectRecommendation() {
        var request = sourceRequest("推荐一款茶", false);
        Tea disabled = cardTea(2L, "白牡丹");
        disabled.setEnabled(0);
        stubRecommendation(request.message(), List.of(cardTea(1L, "龙井")), "推荐龙井。", selection("1"));
        when(teaMapper.findCurrentFavoritesForAi(8L)).thenReturn(List.of(disabled));
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.sources()).doesNotContain(AiAnswerSource.USER_FAVORITES);
        verify(teaMapper, never()).selectAiPersonalizedTea(any(), any(), any(), any(), any(), any(), anyBoolean());
    }

    @Test void automaticFavoriteQueryFailureRefundsPoints() {
        var request = sourceRequest("今天推荐什么茶？", false);
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(IN_SCOPE,
                RECOMMEND, null, request.message(), 1));
        when(teaMapper.findCurrentFavoritesForAi(8L)).thenThrow(new IllegalStateException("database unavailable"));
        var text = new StringBuilder();
        assertThatThrownBy(() -> service.stream(8L, request, text::append, System.nanoTime()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(text.toString()).isEmpty();
        verify(refunds).refundNow(SETTLEMENT_ID);
        verifyNoInteractions(deepSeekClient);
    }

    @Test void namedRecommendationIsNotReplacedByFavoriteCandidates() {
        var request = sourceRequest("推荐龙井或碧螺春", false);
        stubRecommendation(request.message(), List.of(), "推荐龙井。", selection("1"));
        when(teaMapper.findCurrentFavoritesForAi(8L)).thenReturn(List.of(cardTea(3L, "白牡丹")));
        when(teaMapper.findEnabledNamesInQuestion(any())).thenReturn(List.of(cardTea(1L, "龙井"), cardTea(2L, "碧螺春")));
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.recommendCards()).extracting(AiChatTeaCard::name).containsExactly("龙井");
        verify(teaMapper, never()).selectAiPersonalizedTea(any(), any(), any(), any(), any(), any(), anyBoolean());
    }

    @Test void ordinaryRecommendationLimitsFavoriteSummaryAndAllowsLaterCandidate() {
        var request = sourceRequest("推荐一款茶", false);
        stubRecommendation(request.message(), List.of(), "推荐新茶12。", selection("112"));
        List<Tea> saved = java.util.stream.IntStream.rangeClosed(1, 21)
                .mapToObj(i -> cardTea(i, "收藏茶" + i)).toList();
        List<Tea> candidates = java.util.stream.IntStream.rangeClosed(1, 12)
                .mapToObj(i -> cardTea(100 + i, "新茶" + i)).toList();
        when(teaMapper.findCurrentFavoritesForAi(8L)).thenReturn(saved);
        when(teaMapper.selectAiPersonalizedTea(eq(8L), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(candidates);
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.recommendCards()).extracting(AiChatTeaCard::name).containsExactly("新茶12");
        verify(deepSeekClient).stream(contains("收藏偏好推荐规则"), argThat(prompt ->
                prompt.contains("\"sampleSize\":20") && !prompt.contains("收藏茶")), anyInt(), any());
    }

    @Test void favoriteListUsesOnlyCurrentUserAndNoAnswerModel() {
        var request = sourceRequest("我收藏了哪些茶", false);
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(IN_SCOPE,
                TeaQuestionClassifier.Intent.GENERAL, null, request.message(), null, FavoriteMode.LIST));
        when(teaMapper.findCurrentFavoritesForAi(8L)).thenReturn(List.of(cardTea(2L,"白牡丹")));
        StringBuilder text = new StringBuilder();
        var result = service.stream(8L, request, text::append, System.nanoTime());
        assertThat(text.toString()).contains("白牡丹");
        assertThat(result.sources()).contains(AiAnswerSource.USER_FAVORITES);
        verify(teaMapper).findCurrentFavoritesForAi(8L);
        verifyNoInteractions(deepSeekClient);
    }

    @Test void favoriteRecommendationUsesSameEligibleTeaForBodyAndCards() {
        var request = sourceRequest("推荐没收藏过的茶", false);
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(IN_SCOPE,
                RECOMMEND, null, request.message(), 1, FavoriteMode.EXCLUDE_EVER));
        when(teaMapper.selectFavoriteAwareTea(eq(8L), eq("EXCLUDE_EVER"), any(), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(List.of(cardTea(3L,"龙井")));
        publishAnswer("推荐已收藏的白牡丹。", selection("2,3"));
        StringBuilder text = new StringBuilder();
        var result = service.stream(8L, request, text::append, System.nanoTime());
        assertThat(text.toString()).contains("龙井").doesNotContain("白牡丹");
        assertThat(result.recommendCards()).extracting(AiChatTeaCard::name).containsExactly("龙井");
        assertThat(result.sources()).contains(AiAnswerSource.USER_FAVORITES);
        verify(teaMapper, never()).findCurrentFavoritesForAi(any());
    }

    @Test void emptyFavoriteCandidatesDoNotFallBackToOrdinaryRecommendation() {
        var request = sourceRequest("推荐从未收藏的茶", false);
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(IN_SCOPE,
                RECOMMEND, null, request.message(), 1, FavoriteMode.EXCLUDE_EVER));
        when(teaMapper.selectFavoriteAwareTea(any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(List.of());
        var text = new StringBuilder();
        var result = service.stream(8L, request, text::append, System.nanoTime());
        assertThat(text.toString()).contains("从未收藏");
        assertThat(result.recommendCards()).isEmpty();
        verifyNoInteractions(deepSeekClient);
        verify(teaMapper, never()).selectTopRankedEnabledTea(any(),any(),any(),any(),any(),anyBoolean());
    }

    @Test void favoriteDatabaseFailureRefundsAndDoesNotInventRecords() {
        var request = sourceRequest("我的收藏", false);
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(IN_SCOPE,
                TeaQuestionClassifier.Intent.GENERAL, null, request.message(), null, FavoriteMode.LIST));
        when(teaMapper.findCurrentFavoritesForAi(8L)).thenThrow(new IllegalStateException("db unavailable"));
        var text = new StringBuilder();
        assertThatThrownBy(() -> service.stream(8L, request, text::append, System.nanoTime()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(text.toString()).isEmpty();
        verify(refunds).refundNow(SETTLEMENT_ID);
        verifyNoInteractions(deepSeekClient);
    }

    @Test void invalidFavoriteSelectionRefundsWithoutShowingModelText() {
        var request = sourceRequest("推荐没收藏过的茶", false);
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(IN_SCOPE,
                RECOMMEND, null, request.message(), 1, FavoriteMode.EXCLUDE_EVER));
        when(teaMapper.selectFavoriteAwareTea(any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(List.of(cardTea(3L,"龙井")));
        publishAnswer("随意编造的正文", selection("99"));
        var text = new StringBuilder();
        assertThatThrownBy(() -> service.stream(8L, request, text::append, System.nanoTime()))
                .isInstanceOfSatisfying(DeepSeekException.class,
                        e -> assertThat(e.reason).isEqualTo("INVALID_RECOMMENDATION"));
        assertThat(text.toString()).isEmpty();
        verify(refunds).refundNow(SETTLEMENT_ID);
    }

    @Test
    void successfulFullBrewQuestionReturnsOnlyAvailableCatalogParameters() {
        var request = new AiChatRequest("龙井怎么泡？", "杭州", null, null, "brew-card", List.of(), true);
        Tea tea = greenTea("龙井", 85, 90);
        tea.setBrewTime(null);
        when(classifier.classify(request.message(), request.history())).thenReturn(
                new TeaQuestionClassifier.Result(IN_SCOPE, BREW_GUIDE, "龙井", request.message()));
        when(teaMapper.findEnabledByNameFragment("龙井")).thenReturn(List.of(tea));

        assertThat(service.stream(8L, request, ignored -> {}, System.nanoTime()))
                .isEqualTo(new AiChatResult(new AiChatBrewCard("龙井", 85, null), List.of()));
        verify(deepSeekClient).stream(contains("本次页面已有冲泡参数卡片"),
                contains("建议水温85℃"), anyInt(), any());
    }

    @Test
    void followUpComparisonAndLegacyClientsKeepPlainText() {
        var questions = List.of(
                new AiChatRequest("那泡多久？", "杭州", null, null, "follow-up", List.of(), true),
                new AiChatRequest("龙井和碧螺春怎么泡？", "杭州", null, null, "compare-tea", List.of(), true),
                new AiChatRequest("龙井怎么泡？", "杭州", null, null, "legacy-client")
        );
        when(classifier.classify(any(), any())).thenReturn(
                new TeaQuestionClassifier.Result(IN_SCOPE, BREW_GUIDE, "龙井", "龙井怎么泡？"));
        when(teaMapper.findEnabledByNameFragment("龙井")).thenReturn(List.of(greenTea("龙井", 85, 90)));

        for (var request : questions) {
            assertThat(service.stream(8L, request, ignored -> {}, System.nanoTime())).isNull();
        }

        verify(deepSeekClient, times(3)).stream(eq(AiAnswerPromptBuilder.build(BREW_GUIDE)),
                contains("85℃、90秒"), anyInt(), any());
    }

    @Test
    void recommendationCardUsesOnlyMentionedEnabledTeaAndAvailableFields() {
        var request = recRequest("下午犯困，推荐一款茶", "recommend-card");
        stubRecommendation(request.message(), List.of(cardTea(25L, "龙井")), "建议试试龙井，午后少量饮用。", selection("25"));

        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());

        assertThat(result).isEqualTo(new AiChatResult(null, List.of(new AiChatTeaCard(
                25L, "龙井", "绿茶", "/uploads/tea/25.png",
                List.of("清香", "鲜爽"), "中", 85, 90))));
        var prompt = ArgumentCaptor.forClass(String.class);
        verify(deepSeekClient).stream(eq(AiAnswerPromptBuilder.buildRecommendation(1)), prompt.capture(), eq(2000), any());
        assertThat(prompt.getValue()).contains("候选茶叶 ID 与完整名称", "\"25\":\"龙井\"");
    }

    @Test
    void multipleRecommendationRequestReturnsCardsInAnswerOrder() {
        var request = recRequest("推荐三款适合下午喝的茶", "recommend-multi");
        stubRecommendation(3, request.message(), List.of(
                cardTea(1L, "龙井"), cardTea(2L, "碧螺春"), cardTea(3L, "铁观音")),
                "可以试试铁观音、碧螺春和龙井。", selection("3,2,1"));

        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());

        assertThat(result.recommendCards()).extracting(AiChatTeaCard::name)
                .containsExactly("铁观音", "碧螺春", "龙井");
    }

    @Test
    void negatedTeaMentionedFirstIsNotSelected() {
        var request = recRequest("推荐一款茶", "recommend-single");
        stubRecommendation(request.message(), List.of(cardTea(1L, "龙井"), cardTea(2L, "碧螺春")),
                "不推荐龙井，更适合你的是碧螺春。<rec", selection("2").substring(4));

        StringBuilder visible = new StringBuilder();
        var result = service.stream(8L, request, visible::append, System.nanoTime());
        assertThat(visible.toString()).isEqualTo("不推荐龙井，更适合你的是碧螺春。");

        assertThat(result.recommendCards()).extracting(AiChatTeaCard::name).containsExactly("碧螺春");
    }

    @Test
    void recommendationAnswerWithoutCandidateMentionDoesNotReturnCard() {
        var request = recRequest("推荐一款茶", "recommend-no-mention");
        stubRecommendation(request.message(), List.of(cardTea(1L, "龙井")), "今天适合喝点清淡的。");

        assertThat(service.stream(8L, request, ignored -> {}, System.nanoTime())).isNull();
    }

    @Test
    void noEnabledCandidatesDoesNotCreateRecommendationCard() {
        var request = recRequest("推荐一款茶", "recommend-empty-catalog");
        stubRecommendation(request.message(), List.of(), "暂时没有合适的茶。");

        assertThat(service.stream(8L, request, ignored -> {}, System.nanoTime())).isNull();
    }

    @Test
    void legacyClientKeepsPlainAnswerWithoutRecommendationCards() {
        var request = new AiChatRequest("推荐一款茶", "泉州市", null, null,
                "legacy-recommend", List.of());
        stubRecommendation(request.message(), List.of(cardTea(25L, "龙井")), "建议试试龙井。");

        assertThat(service.stream(8L, request, ignored -> {}, System.nanoTime())).isNull();

        var prompt = ArgumentCaptor.forClass(String.class);
        verify(deepSeekClient).stream(any(), prompt.capture(), anyInt(), any());
        assertThat(prompt.getValue()).doesNotContain("本次页面已有推荐卡片");
        verify(teaMapper, never()).findEnabledNamesInQuestion(any());
    }

    @Test
    void recommendationCardSanitizesInvalidCatalogFields() {
        var request = recRequest("推荐一款茶", "recommend-invalid-fields");
        Tea tea = cardTea(9L, "白茶");
        tea.setCategory("  ");
        tea.setImageUrl(" ");
        tea.setFlavorTags("{broken");
        tea.setCaffeine("超高");
        tea.setBrewTemp(101);
        tea.setBrewTime(0);
        stubRecommendation(request.message(), List.of(tea), "推荐白茶。", selection("9"));

        var card = service.stream(8L, request, ignored -> {}, System.nanoTime()).recommendCards().get(0);

        assertThat(card.category()).isNull();
        assertThat(card.imageUrl()).isNull();
        assertThat(card.flavors()).isEmpty();
        assertThat(card.caffeine()).isNull();
        assertThat(card.brewTemp()).isNull();
        assertThat(card.brewTime()).isNull();
    }

    @Test
    void newClientPrefersTeasNamedInQuestionAsCandidates() {
        var request = recRequest("龙井和碧螺春只选一款", "recommend-named");
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(
                IN_SCOPE, RECOMMEND, null, request.message()));
        when(questionnaireMapper.selectOne(any())).thenReturn(questionnaire());
        when(weatherService.getPublicWeather("泉州市", null, null)).thenReturn(weather());
        when(teaMapper.findEnabledNamesInQuestion(request.message())).thenReturn(
                List.of(cardTea(1L, "龙井"), cardTea(2L, "碧螺春")));
        publishAnswer("推荐龙井，碧螺春留到下次。", selection("1,2"));

        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());

        assertThat(result.recommendCards()).extracting(AiChatTeaCard::name)
                .containsExactly("龙井");
        verify(teaMapper, never()).selectTopRankedEnabledTea(any(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void recommendationCardAcceptsShorterTeaNameUsedInAnswer() {
        var request = recRequest("推荐龙井", "recommend-fragment");
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(
                IN_SCOPE, RECOMMEND, "龙井", request.message()));
        when(teaMapper.findEnabledByNameFragment("龙井")).thenReturn(List.of(cardTea(7L, "西湖龙井")));
        publishAnswer("推荐龙井，清香鲜爽。", selection("7"));

        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());

        assertThat(result.recommendCards()).extracting(AiChatTeaCard::name).containsExactly("西湖龙井");
        verifyNoInteractions(weatherService, questionnaireMapper);
    }

    @BeforeEach
    void prepareLog() {
        when(weatherService.isUsableForChat(any())).thenAnswer(invocation -> {
            WeatherResponse weather = invocation.getArgument(0);
            return WeatherValidity.isReliableForChat(weather, 30, OffsetDateTime.now(ZoneOffset.ofHours(8)));
        });
        when(questionLogs.start(any(), any(), anyLong())).thenReturn(ticket);
        when(settlements.begin(any(), any())).thenReturn(new AiChatSettlementService.Lease(SETTLEMENT_ID, ATTEMPT_TOKEN));
        when(settlements.markDeliveryStarted(anyLong(), any())).thenReturn(true);
        when(settlements.markSuccess(anyLong(), any())).thenReturn(true);
        when(settlements.failBeforeDelivery(anyLong(), any(), any())).thenReturn(true);
        when(settlements.markDeliveryUncertain(anyLong(), any(), any())).thenReturn(true);
        when(refunds.refundNow(anyLong())).thenReturn(AiChatRefundService.RefundOutcome.REFUNDED);
    }

    @AfterEach
    void shutdownRetry() {
        retry.shutdown();
    }

    @Test
    void expiredWhileQueuedNeverChargesOrStartsClassification() {
        var request = new AiChatRequest("铁观音怎么泡？", "泉州市", null, null, "queued");
        long queuedAt = System.nanoTime() - TimeUnit.SECONDS.toNanos(51);
        assertThatThrownBy(() -> service.stream(8L, request, ignored -> {}, queuedAt))
                .isInstanceOfSatisfying(DeepSeekException.class, error -> assertThat(error.reason).isEqualTo("READ_TIMEOUT"));
        verifyNoInteractions(settlements, rateLimiter, classifier, deepSeekClient, questionLogs);
    }

    @Test
    void budgetExhaustedAfterChargingRefundsWithoutCallingTheModelAgain() {
        properties.setChatTotalTimeoutSeconds(1);
        var request = new AiChatRequest("问茶", "泉州市", null, null, "timeout");
        when(classifier.classify(any(), any())).thenAnswer(invocation -> {
            Thread.sleep(10_000);
            return new TeaQuestionClassifier.Result(IN_SCOPE, BREW_GUIDE, null, request.message());
        });
        assertThatThrownBy(() -> service.stream(8L, request, ignored -> {}))
                .isInstanceOfSatisfying(DeepSeekException.class, error -> assertThat(error.reason).isEqualTo("READ_TIMEOUT"));
        verify(classifier).classify(request.message(), request.history());
        verify(settlements).begin(8L, "timeout");
        verify(refunds).refundNow(SETTLEMENT_ID);
        verifyNoInteractions(deepSeekClient, teaMapper);
    }

    @Test
    void retrySuccessChargesPointsOnlyOnce() {
        properties.setChatRetryDelayMillis(0);
        var request = new AiChatRequest("铁观音怎么泡？", "泉州市", null, null, "retry-success");
        when(classifier.classify(any(), any())).thenThrow(new DeepSeekException("CONNECT_TIMEOUT", "连接超时"))
                .thenReturn(new TeaQuestionClassifier.Result(IN_SCOPE, BREW_GUIDE, "铁观音", request.message()));
        when(teaMapper.findEnabledByNameFragment("铁观音")).thenReturn(List.of(tea()));
        service.stream(8L, request, ignored -> {});
        verify(classifier, times(2)).classify(request.message(), request.history());
        verify(deepSeekClient).stream(any(), any(), anyInt(), any());
        verify(settlements).begin(8L, "retry-success");
        verify(questionLogs).start(eq(8L), eq("retry-success"), anyLong());
        verify(questionLogs).retried(eq(ticket), argThat(info -> info.stage() == AiFailureLog.Stage.CLASSIFY
                && info.reason().equals("CONNECT_TIMEOUT") && info.delayMs() == 0));
        verify(questionLogs).classified(eq(ticket), any(), eq(1));
        verify(questionLogs).finish(eq(ticket), any(), eq(AiQuestionStatus.SUCCESS), eq(1));
        verify(refunds, never()).refundNow(anyLong());
        verify(rateLimiter).check(8L, "chat");
    }

    @Test
    void retryFailureRefundsPointsOnlyOnce() {
        properties.setChatRetryDelayMillis(0);
        var request = new AiChatRequest("铁观音怎么泡？", "泉州市", null, null, "retry-failure");
        when(classifier.classify(any(), any())).thenThrow(DeepSeekException.http(504));
        assertThatThrownBy(() -> service.stream(8L, request, ignored -> {})).isInstanceOf(DeepSeekException.class);
        verify(classifier, times(2)).classify(any(), any());
        verify(questionLogs).retried(eq(ticket), argThat(info -> info.reason().equals("UPSTREAM_HTTP_504")));
        verify(settlements).begin(8L, "retry-failure");
        verify(refunds).refundNow(SETTLEMENT_ID);
        verify(questionLogs).failed(eq(ticket), isNull(), eq(AiQuestionStatus.FAILED), eq(1),
                eq(AiFailureLog.Stage.CLASSIFY), any(DeepSeekException.class));
        verifyNoInteractions(deepSeekClient);
    }

    @Test
    void resolvesFollowUpUsingNamedTeaWithoutRankingOrWeather() {
        var history = List.of(new TeaQuestionClassifier.Turn(TeaQuestionClassifier.Role.assistant, "刚才聊了铁观音"));
        var request = new AiChatRequest("那水温呢？", "泉州市", null, null, "followup", history);
        when(classifier.classify(request.message(), history)).thenReturn(new TeaQuestionClassifier.Result(
                TeaQuestionClassifier.Scope.IN_SCOPE, TeaQuestionClassifier.Intent.BREW_GUIDE, "铁观音", "铁观音用多少度的水？"));
        when(teaMapper.findEnabledByNameFragment("铁观音")).thenReturn(List.of(tea()));
        service.stream(8L, request, ignored -> {});
        verify(deepSeekClient).stream(any(), contains("95℃、15秒"), anyInt(), any());
        verify(settlements).begin(8L, "followup");
        verifyNoInteractions(weatherService, questionnaireMapper);
    }

    @Test
    void missingTeaDoesNotFallBackToAnotherTea() {
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(
                TeaQuestionClassifier.Scope.IN_SCOPE, TeaQuestionClassifier.Intent.TEA_INFO, "云岭春芽", "云岭春芽是什么茶？"));
        List<String> chunks = new ArrayList<>();
        service.stream(8L, new AiChatRequest("云岭春芽是什么茶？", "泉州市", null, null), chunks::add);
        assertThat(chunks).containsExactly("目前茶库没有「云岭春芽」的专属资料。");
        verify(questionLogs).finish(eq(ticket), any(), eq(AiQuestionStatus.TEA_NOT_FOUND), eq(0));
        verifyNoInteractions(deepSeekClient, weatherService);
    }

    @Test
    void unrelatedQuestionReturnsScopeHintWithoutRetrieval() {
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(
                TeaQuestionClassifier.Scope.OUT_OF_SCOPE, null, null, null));
        List<String> chunks = new ArrayList<>();
        service.stream(8L, new AiChatRequest("写作业", "泉州市", null, null), chunks::add);
        assertThat(chunks).singleElement().asString().contains("茶具");
        verify(questionLogs).finish(eq(ticket), any(), eq(AiQuestionStatus.OUT_OF_SCOPE), eq(0));
        verifyNoInteractions(deepSeekClient, teaMapper, weatherService);
    }

    @Test
    void duplicateRequestCannotStartAnotherReplyOrRefundTheFirstRequest() {
        var request = new AiChatRequest("铁观音怎么泡？", "泉州市", null, null, "repeat");
        var duplicate = new BizException(PointService.CHAT_REQUEST_ALREADY_ACCEPTED, "这条问茶请求已受理");
        doThrow(duplicate).when(settlements).begin(8L, "repeat");
        assertThatThrownBy(() -> service.stream(8L, request, ignored -> {})).isSameAs(duplicate);
        verifyNoInteractions(classifier, deepSeekClient);
        verify(refunds, never()).refundNow(anyLong());
        verifyNoInteractions(questionLogs);
    }

    @Test
    void classificationFailureRefundsSameRequest() {
        when(classifier.classify(any(), any())).thenThrow(new BizException(50301, "模型超时"));
        var request = new AiChatRequest("问茶", "泉州市", null, null, "failure");
        assertThatThrownBy(() -> service.stream(8L, request, ignored -> {})).isInstanceOf(BizException.class);
        verify(settlements).begin(8L, "failure");
        verify(refunds).refundNow(SETTLEMENT_ID);
    }

    @Test
    void streamsDeepSeekChunksUsingTheUsersQuestionnaireWeatherAndEnabledTeaCatalog() {
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(
                TeaQuestionClassifier.Scope.IN_SCOPE, TeaQuestionClassifier.Intent.RECOMMEND, null, "下午犯困，适合喝什么茶？"));

        when(questionnaireMapper.selectOne(any())).thenReturn(questionnaire());
        when(teaMapper.selectTopRankedEnabledTea(any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(List.of(tea()));
        when(weatherService.getPublicWeather("泉州市", null, null)).thenReturn(weather());
        List<String> receivedChunks = new ArrayList<>();
        doAnswer(invocation -> {
            Consumer<String> onDelta = invocation.getArgument(3);
            onDelta.accept("建议试试铁观音，");
            onDelta.accept("午后少量饮用。");
            return null;
        }).when(deepSeekClient).stream(any(), any(), anyInt(), any());

        service.stream(8L, new AiChatRequest("下午犯困，适合喝什么茶？", "泉州市", null, null), receivedChunks::add);

        assertThat(receivedChunks).containsExactly("建议试试铁观音，", "午后少量饮用。");
        verify(rateLimiter).check(8L, "chat");
        verify(deepSeekClient).stream(any(), contains("用户问题：下午犯困，适合喝什么茶？"), anyInt(), any());
        verify(deepSeekClient).stream(any(), contains("铁观音"), anyInt(), any());
    }

    @Test
    void ambiguousReferencePassesOrderedHistoryAndOnlyTheTeaQuestion() {
        var history = List.of(new Turn(user, "龙井和碧螺春怎么泡？"),
                new Turn(assistant, "这两款茶的冲泡时间不同。"));
        var request = new AiChatRequest("那款泡多久？顺便写作业", "泉州市", null, null, "ambiguous", history);
        when(classifier.classify(request.message(), history)).thenReturn(
                new TeaQuestionClassifier.Result(IN_SCOPE, BREW_GUIDE, null, "那款泡多久？"));
        when(teaMapper.findEnabledNamesInQuestion("那款泡多久？")).thenReturn(List.of());

        service.stream(8L, request, ignored -> {});

        var system = ArgumentCaptor.forClass(String.class);
        var prompt = ArgumentCaptor.forClass(String.class);
        verify(deepSeekClient).stream(system.capture(), prompt.capture(), anyInt(), any());
        assertThat(system.getValue()).contains("候选茶名", "请用户选择", "不得擅自选择");
        assertThat(prompt.getValue()).containsSubsequence(mapper.writeValueAsString(history), "用户问题：那款泡多久？")
                .doesNotContain("写作业");
        verify(teaMapper, never()).findEnabledByNameFragment(any());
        verifyNoInteractions(weatherService, questionnaireMapper);
    }

    @Test
    void selectedTeaUsesOnlyItsOwnParametersAfterClarification() {
        var history = List.of(new Turn(user, "龙井和碧螺春怎么泡？"), new Turn(assistant, "两款茶的泡法不同。"),
                new Turn(user, "那款泡多久？"), new Turn(assistant, "你指的是龙井还是碧螺春？"));
        var request = new AiChatRequest("碧螺春", "泉州市", null, null, "selected", history);
        when(classifier.classify(request.message(), history)).thenReturn(
                new TeaQuestionClassifier.Result(IN_SCOPE, BREW_GUIDE, "碧螺春", "碧螺春泡多久？"));
        when(teaMapper.findEnabledByNameFragment("碧螺春")).thenReturn(List.of(greenTea("碧螺春", 80, 30)));

        service.stream(8L, request, ignored -> {});

        var prompt = ArgumentCaptor.forClass(String.class);
        verify(deepSeekClient).stream(any(), prompt.capture(), anyInt(), any());
        assertThat(prompt.getValue()).contains("碧螺春泡多久？", "80℃、30秒").doesNotContain("龙井", "近期对话记录");
        verify(teaMapper).findEnabledByNameFragment("碧螺春");
        verify(teaMapper, never()).findEnabledByNameFragment("龙井");
        verifyNoInteractions(weatherService, questionnaireMapper);
    }

    @Test
    void generalBrewingQuestionDoesNotRequireTeaName() {
        var request = new AiChatRequest("怎么泡才不苦？", "泉州市", null, null, "general");
        when(classifier.classify(request.message(), request.history())).thenReturn(
                new TeaQuestionClassifier.Result(IN_SCOPE, BREW_GUIDE, null, request.message()));

        service.stream(8L, request, ignored -> {});

        var prompt = ArgumentCaptor.forClass(String.class);
        verify(deepSeekClient).stream(contains("即使没有茶名，也应直接回答"), prompt.capture(), anyInt(), any());
        assertThat(prompt.getValue()).contains(request.message(), "本次未提供匹配的茶库资料")
                .doesNotContain("近期对话记录", "当前没有可推荐的茶叶");
        verify(teaMapper, never()).findEnabledByNameFragment(any());
        verifyNoInteractions(weatherService, questionnaireMapper);
    }

    @Test
    void conciseTeaMasterPromptKeepsTheConfiguredStreamingBudget() {
        properties.setChatMaxTokens(765);
        var request = new AiChatRequest("龙井泡多久？", "杭州", null, null, "short-answer");
        when(classifier.classify(request.message(), request.history())).thenReturn(
                new TeaQuestionClassifier.Result(IN_SCOPE, BREW_GUIDE, "龙井", request.message()));
        when(teaMapper.findEnabledByNameFragment("龙井")).thenReturn(List.of(greenTea("龙井", 85, 25)));

        service.stream(8L, request, ignored -> {});

        var system = ArgumentCaptor.forClass(String.class);
        verify(deepSeekClient).stream(system.capture(), contains("85℃、25秒"), eq(765), any());
        assertThat(system.getValue()).contains("一盏茗", "茶师", "10～40字", "只答所问的参数",
                "不重复上一轮", "详细", "不要主动说明茶库", "纯文本");
    }

    @Test
    void teaCatalogKeepsOnlyValidFieldsAndDoesNotInventMissingParameters() {
        var request = new AiChatRequest("这些茶怎么泡？", "杭州", null, null, "partial-catalog");
        when(classifier.classify(request.message(), request.history())).thenReturn(
                new TeaQuestionClassifier.Result(IN_SCOPE, BREW_GUIDE, null, request.message()));
        Tea temperatureOnly = new Tea();
        temperatureOnly.setName("龙井");
        temperatureOnly.setBrewTemp(85);
        temperatureOnly.setFlavorTags("[]");
        Tea timeOnly = new Tea();
        timeOnly.setName("白茶");
        timeOnly.setBrewTime(60);
        timeOnly.setFlavorTags("null");
        Tea missing = new Tea();
        missing.setName("红茶");
        missing.setBrewTemp(101);
        missing.setBrewTime(0);
        when(teaMapper.findEnabledNamesInQuestion(request.message())).thenReturn(
                List.of(temperatureOnly, timeOnly, missing, new Tea()));

        service.stream(8L, request, ignored -> {});

        var prompt = ArgumentCaptor.forClass(String.class);
        verify(deepSeekClient).stream(any(), prompt.capture(), anyInt(), any());
        assertThat(prompt.getValue()).endsWith("龙井（建议水温85℃）；白茶（建议浸泡60秒）；红茶")
                .doesNotContain("null", "[]", "101℃");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(TeaQuestionClassifier.Intent.class)
    void streamsUsingThePromptForTheClassifiedIntent(TeaQuestionClassifier.Intent intent) {
        var request = new AiChatRequest("我想了解龙井。", "杭州", null, null, "intent-format");
        when(classifier.classify(request.message(), request.history())).thenReturn(
                new TeaQuestionClassifier.Result(IN_SCOPE, intent, "龙井", request.message()));
        when(teaMapper.findEnabledByNameFragment("龙井")).thenReturn(List.of(greenTea("龙井", 85, 25)));

        service.stream(8L, request, ignored -> {});

        verify(deepSeekClient).stream(eq(AiAnswerPromptBuilder.build(intent)),
                contains("85℃、25秒"), eq(intent == TeaQuestionClassifier.Intent.RECOMMEND ? 2000 : 800), any());
        verifyNoInteractions(weatherService, questionnaireMapper);
    }

    @Test
    void multipleTeaQuestionIncludesBothTeaRecords() {
        var request = new AiChatRequest("龙井和碧螺春怎么泡？", "泉州市", null, null, "compare");
        when(classifier.classify(request.message(), request.history())).thenReturn(
                new TeaQuestionClassifier.Result(IN_SCOPE, BREW_GUIDE, null, request.message()));
        when(teaMapper.findEnabledNamesInQuestion(request.message())).thenReturn(
                List.of(greenTea("龙井", 85, 25), greenTea("碧螺春", 80, 30)));

        service.stream(8L, request, ignored -> {});

        var prompt = ArgumentCaptor.forClass(String.class);
        verify(deepSeekClient).stream(any(), prompt.capture(), anyInt(), any());
        assertThat(prompt.getValue()).containsSubsequence("茶库资料", "龙井", "85℃、25秒", "碧螺春", "80℃、30秒");
        verify(teaMapper, never()).findEnabledByNameFragment(any());
        verifyNoInteractions(weatherService, questionnaireMapper);
    }

    @Test
    void unclearQuestionPromptsForDetailsWithoutRetrieval() {
        var request = new AiChatRequest("这个怎么弄？", "泉州市", null, null, "unclear");
        when(classifier.classify(request.message(), request.history())).thenReturn(
                new TeaQuestionClassifier.Result(TeaQuestionClassifier.Scope.UNCLEAR, null, null, null));
        List<String> chunks = new ArrayList<>();

        service.stream(8L, request, chunks::add);

        assertThat(chunks).containsExactly("你想了解哪款茶，或者想解决什么问题？");
        verify(questionLogs).finish(eq(ticket), any(), eq(AiQuestionStatus.CLARIFICATION), eq(0));
        verifyNoInteractions(deepSeekClient, teaMapper, weatherService, questionnaireMapper);
    }

    /** 模拟模型的 HTTP 响应，实际执行分类解析、提示词组装、茶库路由和流式解码。 */
    @Test
    void threeTurnsPassHistoryToTheClassifierAndResolveTheSelectedTea() {
        var ai = new AiProperties();
        ai.setBaseUrl("http://tea.test");
        ai.setApiKey("test");
        ai.setModel("test");
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        expectTurn(server, "龙井和碧螺春怎么泡？", null, "龙井和碧螺春怎么泡？",
                "龙井建议25秒，碧螺春建议30秒。", "85℃、25秒", "80℃、30秒");
        expectTurn(server, "龙井建议25秒，碧螺春建议30秒。", null, "那款泡多久？",
                "你指的是龙井还是碧螺春？", "近期对话记录", "龙井和碧螺春怎么泡？", "那款泡多久？");
        expectTurn(server, "你指的是龙井还是碧螺春？", "碧螺春", "碧螺春泡多久？",
                "碧螺春建议30秒。", "碧螺春泡多久？", "80℃、30秒");

        verifyConversation(ai, builder.build());
        server.verify();
    }

    private void expectTurn(MockRestServiceServer server, String context, String tea, String query,
                            String reply, String... promptParts) {
        String url = "http://tea.test/chat/completions";
        String result = mapper.writeValueAsString(new TeaQuestionClassifier.Result(IN_SCOPE, BREW_GUIDE, tea, query));
        String classification = mapper.writeValueAsString(
                Map.of("choices", List.of(Map.of("message", Map.of("content", result)))));
        server.expect(requestTo(url)).andExpect(request -> {
            var body = mapper.readTree(((MockClientHttpRequest) request).getBodyAsBytes());
            assertThat(body.get("stream").asBoolean()).isFalse();
            assertThat(body.at("/messages/1/content").asString()).contains(context);
        }).andRespond(withSuccess(classification, MediaType.APPLICATION_JSON));
        String delta = mapper.writeValueAsString(Map.of("choices", List.of(Map.of("delta", Map.of("content", reply)))));
        server.expect(requestTo(url)).andExpect(request -> {
            var body = mapper.readTree(((MockClientHttpRequest) request).getBodyAsBytes());
            assertThat(body.get("stream").asBoolean()).isTrue();
            assertThat(body.at("/messages/1/content").asString()).contains(promptParts);
        }).andRespond(withSuccess("data: " + delta + "\n\ndata: [DONE]\n\n", MediaType.TEXT_EVENT_STREAM));
    }

    /** 手动启用真实分类和流式回答。使用模拟茶库与积分，不接触用户数据。 */
    @Test
    @EnabledIfSystemProperty(named = "tea.live", matches = "true")
    void liveConversationClarifiesThenAnswersSelectedTea() {
        var ai = new AiProperties();
        ai.setBaseUrl(System.getenv("DEEPSEEK_BASE_URL"));
        ai.setApiKey(System.getenv("DEEPSEEK_API_KEY"));
        ai.setModel(System.getenv("DEEPSEEK_CHAT_MODEL"));
        verifyConversation(ai, new HttpClientConfig(new WeatherProperties()).deepSeekRestClient(ai));
    }

    private void verifyConversation(AiProperties ai, RestClient http) {
        var client = new DeepSeekClient(http, ai, mapper);
        var chat = new AiChatService(teaMapper, questionnaireMapper, weatherService, answerSourceBuilder, client, rateLimiter,
                settlements, refunds, ai, new TeaQuestionClassifier(client, mapper), mapper, retry, questionLogs, teaRecordMapper, mock(TeaRecommendFeedbackMapper.class));
        var biluochun = greenTea("碧螺春", 80, 30);
        when(teaMapper.findEnabledNamesInQuestion(any())).thenAnswer(call -> {
            String query = call.getArgument(0);
            return List.of(greenTea("龙井", 85, 25), biluochun).stream()
                    .filter(tea -> query.contains(tea.getName())).toList();
        });
        when(teaMapper.findEnabledByNameFragment("碧螺春")).thenReturn(List.of(biluochun));
        List<Turn> history = new ArrayList<>();
        assertThat(ask(chat, history, "龙井和碧螺春怎么泡？")).contains("龙井", "碧螺春", "25", "30");
        assertThat(ask(chat, history, "那款泡多久？")).contains("龙井", "碧螺春")
                .containsPattern("哪|还是|[？?]").doesNotContain("秒", "分钟");
        verify(teaMapper, never()).findEnabledByNameFragment(any());
        assertThat(ask(chat, history, "碧螺春")).contains("碧螺春").containsPattern("30\\s*秒");
        verify(teaMapper).findEnabledByNameFragment("碧螺春");
    }

    private String ask(AiChatService chat, List<Turn> history, String question) {
        var request = new AiChatRequest(question, "泉州市", null, null, "turn-" + history.size(), List.copyOf(history));
        var reply = new StringBuilder();
        chat.stream(8L, request, reply::append);
        history.add(new Turn(user, question));
        history.add(new Turn(assistant, reply.toString()));
        System.out.println(question + " -> " + reply);
        return reply.toString();
    }

    @Test
    void insufficientPointsSkipsLoggingAndClassification() {
        doThrow(new BizException(40902, "积分不足")).when(settlements).begin(8L, "low");
        var request = new AiChatRequest("龙井怎么泡？", "杭州市", null, null, "low");
        assertThatThrownBy(() -> service.stream(8L, request, ignored -> {})).isInstanceOf(BizException.class);
        verifyNoInteractions(questionLogs, classifier);
        verify(refunds, never()).refundNow(anyLong());
    }

    @Test
    void failedRefundIsDistinctFromFailedAnswer() {
        var request = new AiChatRequest("铁观音怎么泡？", "泉州市", null, null, "refund-error");
        var result = new TeaQuestionClassifier.Result(IN_SCOPE, BREW_GUIDE, "铁观音", request.message());
        when(classifier.classify(any(), any())).thenReturn(result);
        when(teaMapper.findEnabledByNameFragment("铁观音")).thenReturn(List.of(tea()));
        doThrow(new DeepSeekException("READ_TIMEOUT", "超时")).when(deepSeekClient).stream(any(), any(), anyInt(), any());
        var failure = new RuntimeException("private");
        doThrow(failure).when(refunds).refundNow(SETTLEMENT_ID);
        assertThatThrownBy(() -> service.stream(8L, request, ignored -> {}))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(AiChatService.CHAT_REFUND_FAILED));
        verify(questionLogs).failed(ticket, result, AiQuestionStatus.REFUND_FAILED, 0, AiFailureLog.Stage.REFUND, failure);
    }

    @Test
    void partialAnswerFailureRequiresManualReviewWithoutRefund() {
        var request = new AiChatRequest("铁观音怎么泡？", "泉州市", null, null, "partial");
        var result = new TeaQuestionClassifier.Result(IN_SCOPE, BREW_GUIDE, "铁观音", request.message());
        when(classifier.classify(any(), any())).thenReturn(result);
        when(teaMapper.findEnabledByNameFragment("铁观音")).thenReturn(List.of(tea()));
        var failure = DeepSeekException.http(503);
        doAnswer(call -> {
            Consumer<String> publish = call.getArgument(3);
            publish.accept("第一段");
            throw failure;
        }).when(deepSeekClient).stream(any(), any(), anyInt(), any());
        List<String> received = new ArrayList<>();
        assertThatThrownBy(() -> service.stream(8L, request, received::add)).isSameAs(failure);
        assertThat(received).containsExactly("第一段");
        verify(questionLogs).failed(ticket, result, AiQuestionStatus.FAILED, 0, AiFailureLog.Stage.ANSWER, failure);
        verify(settlements).markDeliveryUncertain(eq(SETTLEMENT_ID), eq(ATTEMPT_TOKEN), anyString());
        verify(refunds, never()).refundNow(anyLong());
    }

    @Test
    void logDatabaseFailureDoesNotInterruptDeliveryOrCauseRefund() {
        var database = mock(AiQuestionLogMapper.class);
        when(database.createLog(any())).thenThrow(new RuntimeException("database unavailable"));
        var logs = new AiQuestionLogService(database);
        var chat = new AiChatService(teaMapper, questionnaireMapper, weatherService, answerSourceBuilder, deepSeekClient, rateLimiter,
                settlements, refunds, properties, classifier, mapper, retry, logs, teaRecordMapper, mock(TeaRecommendFeedbackMapper.class));
        var request = new AiChatRequest("铁观音怎么泡？", "泉州市", null, null, "log-down");
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(
                IN_SCOPE, BREW_GUIDE, "铁观音", request.message()));
        when(teaMapper.findEnabledByNameFragment("铁观音")).thenReturn(List.of(tea()));
        doAnswer(call -> {
            Consumer<String> publish = call.getArgument(3);
            publish.accept("95℃");
            return null;
        }).when(deepSeekClient).stream(any(), any(), anyInt(), any());
        List<String> chunks = new ArrayList<>();
        try {
            chat.stream(8L, request, chunks::add);
        } finally {
            logs.shutdown();
        }
        assertThat(chunks).containsExactly("95℃");
        verify(database).createLog(any());
        verify(database, never()).updateProgress(any());
        verify(refunds, never()).refundNow(anyLong());
    }

    private Tea greenTea(String name, int temperature, int seconds) {
        Tea tea = new Tea();
        tea.setName(name);
        tea.setCategory("绿茶");
        tea.setBrewTemp(temperature);
        tea.setBrewTime(seconds);
        tea.setEnabled(1);
        return tea;
    }

    private Questionnaire questionnaire() {
        Questionnaire questionnaire = new Questionnaire();
        questionnaire.setPurpose(0);
        questionnaire.setInsomnia(0);
        questionnaire.setFlavorPreference(0);
        questionnaire.setStrengthPreference(0);
        return questionnaire;
    }

    private Tea tea() {
        Tea tea = new Tea();
        tea.setId(12L);
        tea.setName("铁观音");
        tea.setCategory("青茶");
        tea.setNature("平");
        tea.setCaffeine("中");
        tea.setBrewTemp(95);
        tea.setBrewTime(15);
        tea.setEnabled(1);
        return tea;
    }

    private WeatherResponse weather() {
        return new WeatherResponse("泉州市", new BigDecimal("118.6"), new BigDecimal("24.9"),
                new BigDecimal("25"), 70, "多云", "mild", "open-meteo",
                OffsetDateTime.now(ZoneOffset.ofHours(8)));
    }

    @Test
    void followUpsWorkWithoutCardsAndOldClientsKeepPlainText() {
        String message = "紫砂壶怎么清洗？";
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(
                IN_SCOPE, TeaQuestionClassifier.Intent.TEAWARE, null, message));
        when(teaMapper.findEnabledNamesInQuestion(any())).thenReturn(List.of());
        publishAnswer("清水冲洗。");
        var request = new AiChatRequest(message, "泉州市", null, null, "follow-only", List.of(), true, true, true);
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.brewCard()).isNull();
        assertThat(result.recommendCards()).isEmpty();
        assertThat(result.followUps()).hasSize(3);
        assertThat(service.stream(8L, recRequest(message, "follow-old"), ignored -> {}, System.nanoTime())).isNull();
    }

    @Test
    void missingRecommendationCardsStillReturnFollowUps() {
        String message = "推荐两款绿茶";
        stubRecommendation(2, message, List.of(cardTea(1L, "铁观音")), "茶库中暂无绿茶。", selection(""));
        var request = new AiChatRequest(message, "泉州市", null, null, "follow-empty", List.of(), true, true, true);
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result).isNotNull();
        assertThat(result.recommendCards()).isEmpty();
        assertThat(result.followUps()).hasSizeBetween(2, 3).noneMatch(item -> item.question().contains("铁观音"));
        verify(deepSeekClient).stream(any(), any(), anyInt(), any());
        verify(refunds, never()).refundNow(anyLong());
    }

    @Test
    void returnsFollowUpsAlongsideConfirmedRecommendation() {
        String message = "推荐一款茶";
        stubRecommendation(message, List.of(cardTea(1L, "龙井")), "推荐龙井。", selection("1"));
        var request = new AiChatRequest(message, "泉州市", null, null, "follow-rec", List.of(), true, true, true);
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.recommendCards()).hasSize(1);
        assertThat(result.followUps().get(0).question()).isEqualTo("龙井适合冷泡吗？");
    }

    @Test
    void disabledRecordsCannotBecomeSourcesOrPromptData() {
        var request = sourceRequest("这些茶怎么泡？", false);
        var disabled = cardTea(1L, "旧茶");
        disabled.setEnabled(0);
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(
                IN_SCOPE, BREW_GUIDE, null, request.message()));
        when(teaMapper.findEnabledNamesInQuestion(any())).thenReturn(List.of(disabled));
        publishAnswer("按茶类调整水温。");
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.sources()).containsExactly(AiAnswerSource.AI_GENERAL);
        verify(deepSeekClient).stream(any(), contains("本次未提供匹配的茶库资料"), anyInt(), any());
    }

    private AiChatRequest sourceRequest(String message, boolean confirmed) {
        return new AiChatRequest(message, "泉州市", null, null, "sources", List.of(),
                true, true, true, true, confirmed);
    }

    @Test
    void sourcesAndCardsAndFollowUpsAreReturnedTogether() {
        var request = sourceRequest("推荐一款茶", true);
        stubRecommendation(request.message(), List.of(cardTea(1L, "龙井")), "推荐龙井。", selection("1"));
        when(weatherService.getWeatherForChat("泉州市", null, null)).thenReturn(new WeatherResponse(
                "泉州市", null, null, BigDecimal.TEN, 60, "多云", "mild", "open-meteo", OffsetDateTime.now()));
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.sources()).containsExactly(AiAnswerSource.TEA_CATALOG, AiAnswerSource.USER_PREFERENCE,
                AiAnswerSource.LOCAL_WEATHER);
        assertThat(result.recommendCards()).hasSize(1);
        assertThat(result.followUps()).isNotEmpty();
        verify(deepSeekClient).stream(any(), contains("当前天气：泉州市"), anyInt(), any());
    }

    @Test
    void unconfirmedLocationSkipsWeatherAndDoesNotInventPreference() {
        var request = sourceRequest("推荐一款绿茶", false);
        stubRecommendation(request.message(), List.of(), "暂无匹配的茶。");
        when(questionnaireMapper.selectOne(any())).thenReturn(null);
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.sources()).containsExactly(AiAnswerSource.AI_GENERAL);
        verify(weatherService, never()).getWeatherForChat(any(), any(), any());
        verify(weatherService, never()).getWeather(any(), any(), any());
        verify(weatherService, never()).getPublicWeather(any(), any(), any());
        verify(teaMapper).selectTopRankedEnabledTea(isNull(), isNull(), isNull(), isNull(), isNull(), eq(false));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"fallback", "stale_cache"})
    void excludesUnreliableWeatherFromPromptAndRanking(String source) {
        var request = sourceRequest("推荐一款茶", true);
        stubRecommendation(request.message(), List.of(), "暂无合适的茶。");
        when(weatherService.getWeatherForChat("泉州市", null, null)).thenReturn(new WeatherResponse(
                "北京市", null, null, BigDecimal.TEN, 60, "多云", "mild", source, OffsetDateTime.now()));
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.sources()).containsExactly(AiAnswerSource.USER_PREFERENCE);
        var prompt = ArgumentCaptor.forClass(String.class);
        verify(deepSeekClient).stream(any(), prompt.capture(), anyInt(), any());
        assertThat(prompt.getValue()).contains("未提供有效天气").doesNotContain("北京市", "10℃");
        verify(teaMapper).selectTopRankedEnabledTea(isNull(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void namedTeaOnlyUsesCatalog() {
        var request = sourceRequest("龙井怎么泡？", true);
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(
                IN_SCOPE, TeaQuestionClassifier.Intent.BREW_GUIDE, "龙井", request.message()));
        when(teaMapper.findEnabledByNameFragment("龙井")).thenReturn(List.of(cardTea(1L, "龙井")));
        publishAnswer("玻璃杯冲泡。");
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.sources()).containsExactly(AiAnswerSource.TEA_CATALOG);
        assertThat(result.brewCard()).isNotNull();
        verifyNoInteractions(weatherService, questionnaireMapper);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "西湖龙井怎么冲泡？请给出具体水温和第一泡浸泡秒数。",
            "请问西湖龙井怎么泡，顺便说明水温和浸泡时间",
            "西湖龙井的冲泡方法：请列出水温和时长",
            "西湖龙井怎么泡？"
    })
    void explicitBrewQuestionWithExtraRequirementsReturnsTimerCard(String message) {
        var request = sourceRequest(message, true);
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(
                IN_SCOPE, TeaQuestionClassifier.Intent.BREW_GUIDE, "西湖龙井", message));
        when(teaMapper.findEnabledByNameFragment("西湖龙井"))
                .thenReturn(List.of(cardTea(1L, "西湖龙井")));
        publishAnswer("玻璃杯冲泡。");

        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());

        assertThat(result.brewCard()).isEqualTo(new com.example.backend.ai.vo.AiChatBrewCard("西湖龙井", 85, 90));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "怎么泡？请给出水温和浸泡时间。",
            "西湖龙井怎么泡才不苦？"
    })
    void inferredTeaAndTargetedFollowUpsDoNotReturnTimerCard(String message) {
        var request = sourceRequest(message, true);
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(
                IN_SCOPE, TeaQuestionClassifier.Intent.BREW_GUIDE, "西湖龙井", message));
        when(teaMapper.findEnabledByNameFragment("西湖龙井"))
                .thenReturn(List.of(cardTea(1L, "西湖龙井")));
        publishAnswer("玻璃杯冲泡。");

        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());

        assertThat(result.brewCard()).isNull();
    }

    @Test
    void sourcesAloneAreReturnedButNotForUnclearQuestions() {
        var request = new AiChatRequest("怎么清洗茶杯？", "泉州市", null, null, "only-source",
                List.of(), false, false, false, true, false);
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(
                IN_SCOPE, TeaQuestionClassifier.Intent.TEAWARE, null, request.message()));
        publishAnswer("清水冲洗。");
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.sources()).containsExactly(AiAnswerSource.AI_GENERAL);
        assertThat(result.followUps()).isEmpty();
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(
                TeaQuestionClassifier.Scope.UNCLEAR, null, null, null));
        assertThat(service.stream(8L, sourceRequest("这个呢？", true), ignored -> {}, System.nanoTime())).isNull();
    }

    private WeatherResponse measuredWeather(String source) {
        return new WeatherResponse("泉州市", null, null, BigDecimal.TEN, 60, "多云", "mild", source,
                OffsetDateTime.now(ZoneOffset.ofHours(8)));
    }

    private AiChatRequest confirmedWeatherRequest(String message, String requestId, boolean supportsSources,
                                                  List<Long> previousRecommendedTeaIds) {
        return new AiChatRequest(message, "泉州市", null, null, requestId, List.of(),
                true, true, true, supportsSources, true, previousRecommendedTeaIds);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"fallback,true", "fallback,false", "stale_cache,true", "stale_cache,false"})
    void ordinaryRecommendationNeverTrustsDowngradedWeatherEvenForOldClients(String source, boolean supportsSources) {
        var request = confirmedWeatherRequest("推荐一款茶", "ordinary-weather", supportsSources, List.of());
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(IN_SCOPE,
                RECOMMEND, null, request.message()));
        when(weatherService.getWeatherForChat("泉州市", null, null)).thenReturn(measuredWeather(source));
        when(teaMapper.findEnabledNamesInQuestion(any())).thenReturn(List.of());
        when(teaMapper.selectTopRankedEnabledTea(any(), any(), any(), any(), any(), anyBoolean())).thenReturn(List.of());
        when(teaMapper.selectAiContinuationTea(any(), any(), any(), any(), any(), any(), anyBoolean(),
                any(), any(), any(), any(), any(), anyBoolean())).thenReturn(List.of());
        publishAnswer("暂时没有合适的茶。");

        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());

        var prompt = ArgumentCaptor.forClass(String.class);
        verify(deepSeekClient).stream(any(), prompt.capture(), anyInt(), any());
        assertThat(prompt.getValue()).contains("未提供有效天气").doesNotContain("泉州市", "10℃", "60%");
        assertThat(result.sources()).doesNotContain(AiAnswerSource.LOCAL_WEATHER);
        verify(teaMapper).selectTopRankedEnabledTea(isNull(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void unconfirmedLocationSkipsWeatherEvenForLegacyClient() {
        var request = new AiChatRequest("推荐一款茶", "泉州市", null, null, "legacy-unconfirmed", List.of(),
                true, true, true, false, false);
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(IN_SCOPE,
                RECOMMEND, null, request.message()));
        when(teaMapper.findEnabledNamesInQuestion(any())).thenReturn(List.of());
        when(teaMapper.selectTopRankedEnabledTea(any(), any(), any(), any(), any(), anyBoolean())).thenReturn(List.of());
        when(teaMapper.selectAiContinuationTea(any(), any(), any(), any(), any(), any(), anyBoolean(),
                any(), any(), any(), any(), any(), anyBoolean())).thenReturn(List.of());
        publishAnswer("暂时没有合适的茶。");

        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());

        verify(weatherService, never()).getWeatherForChat(any(), any(), any());
        verify(deepSeekClient).stream(any(), contains("未提供有效天气"), anyInt(), any());
        assertThat(result.sources()).doesNotContain(AiAnswerSource.LOCAL_WEATHER);
    }

    @Test
    void statefulRecommendationUsesMeasuredWeatherOnlyWhenConfirmed() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "sessionSecret", "test-key");
        var filter = new RecommendationSession.Filter(null, null, FavoriteMode.NONE, false, false,
                null, List.of(), List.of(), 1);
        var state = RecommendationSession.State.start(7L, List.of()).update(filter, List.of(), List.of());
        var token = RecommendationSession.encode(mapper, "test-key", state);
        var request = new AiChatRequest("还有其他的吗？", "泉州市", null, null, "state-weather", List.of(),
                true, true, true, true, true, List.of(), true, token, true);
        when(weatherService.getWeatherForChat("泉州市", null, null)).thenReturn(measuredWeather("open-meteo"));
        when(teaMapper.selectAiContinuationTea(eq(7L), eq("NONE"), any(), any(), any(), any(), anyBoolean(),
                any(), any(), any(), any(), any(), anyBoolean())).thenReturn(List.of(cardTea(1L, "龙井")));
        publishAnswer(selection("1"));

        var result = service.stream(7L, request, ignored -> {}, System.nanoTime());

        var climateTag = ArgumentCaptor.forClass(String.class);
        verify(teaMapper).selectAiContinuationTea(eq(7L), eq("NONE"), any(), any(), any(), any(), anyBoolean(),
                climateTag.capture(), any(), any(), any(), any(), anyBoolean());
        assertThat(climateTag.getValue()).isEqualTo("mild");
        assertThat(result.sources()).contains(AiAnswerSource.LOCAL_WEATHER);
        verify(deepSeekClient).stream(any(), contains("当前天气：泉州市"), anyInt(), any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "给我推荐一下适合我的茶叶,false", "推荐一些适合我的茶叶,true"})
    void clearPersonalizedRecommendationReachesTeaSelection(String question, boolean continuing) {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "sessionSecret", "test-key");
        var filter = new RecommendationSession.Filter("红茶", "清淡", FavoriteMode.NONE, false, false,
                null, List.of(), List.of(), 1);
        var state = RecommendationSession.State.start(7L, List.of()).update(filter, List.of(9L), List.of());
        var token = continuing ? RecommendationSession.encode(mapper, "test-key", state) : null;
        var request = new AiChatRequest(question, "泉州市", null, null, "personalized", List.of(),
                true, true, true, true, false, List.of(), true, token, continuing);
        when(classifier.changes(anyString(), any(), anyBoolean()))
                .thenThrow(new DeepSeekException("INVALID_CLASSIFICATION", "模拟无效分类"));
        var tea = cardTea(1L, "祁门红茶");
        tea.setCategory("红茶");
        tea.setSuitableStrength("清淡");
        when(teaMapper.selectAiContinuationTea(eq(7L), eq("NONE"), eq(continuing ? List.of(9L) : List.of()),
                eq(List.of()), eq(continuing ? "红茶" : null), eq(continuing ? "清淡" : null),
                anyBoolean(), any(), any(), any(), any(), any(), anyBoolean())).thenReturn(List.of(tea));
        publishAnswer(selection("1"));

        var result = service.stream(7L, request, ignored -> {}, System.nanoTime());

        assertThat(result.recommendCards()).extracting(AiChatTeaCard::name).containsExactly("祁门红茶");
        var next = RecommendationSession.read(mapper, "test-key", 7L, result.recommendationState(), List.of());
        assertThat(next.filter().count()).isEqualTo(continuing ? 3 : 1);
        verifyNoInteractions(classifier);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"fallback,true", "fallback,false", "stale_cache,true", "stale_cache,false"})
    void statefulRecommendationNeverUsesDowngradedWeather(String source, boolean supportsSources) {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "sessionSecret", "test-key");
        var filter = new RecommendationSession.Filter(null, null, FavoriteMode.NONE, false, false,
                null, List.of(), List.of(), 1);
        var state = RecommendationSession.State.start(7L, List.of()).update(filter, List.of(), List.of());
        var token = RecommendationSession.encode(mapper, "test-key", state);
        var request = new AiChatRequest("还有其他的吗？", "泉州市", null, null, "state-weather", List.of(),
                true, true, true, supportsSources, true, List.of(), true, token, true);
        when(weatherService.getWeatherForChat("泉州市", null, null)).thenReturn(measuredWeather(source));
        when(teaMapper.selectAiContinuationTea(eq(7L), eq("NONE"), any(), any(), any(), any(), anyBoolean(),
                any(), any(), any(), any(), any(), anyBoolean())).thenReturn(List.of(cardTea(1L, "龙井")));
        publishAnswer(selection("1"));

        var result = service.stream(7L, request, ignored -> {}, System.nanoTime());

        var climateTag = ArgumentCaptor.forClass(String.class);
        verify(teaMapper).selectAiContinuationTea(eq(7L), eq("NONE"), any(), any(), any(), any(), anyBoolean(),
                climateTag.capture(), any(), any(), any(), any(), anyBoolean());
        assertThat(climateTag.getValue()).isNull();
        assertThat(result.sources()).doesNotContain(AiAnswerSource.LOCAL_WEATHER);
        verify(deepSeekClient).stream(any(), argThat(prompt -> prompt.contains("未提供有效天气")
                && !prompt.contains("当前天气：泉州市") && !prompt.contains("10℃")), anyInt(), any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"fallback,true", "fallback,false", "stale_cache,true", "stale_cache,false"})
    void continuationRecommendationNeverUsesDowngradedWeather(String source, boolean supportsSources) {
        var request = confirmedWeatherRequest("还有其他的吗？", "continuation-weather", supportsSources, List.of(1L));
        stubContinuation(request, FavoriteMode.NONE, RecommendationAction.ALTERNATIVE, null, null);
        when(weatherService.getWeatherForChat("泉州市", null, null)).thenReturn(measuredWeather(source));
        when(teaMapper.selectAiContinuationTea(eq(8L), eq("NONE"), eq(List.of(1L)), any(), any(), any(),
                anyBoolean(), any(), any(), any(), any(), any(), anyBoolean())).thenReturn(List.of(cardTea(2L, "白牡丹")));
        publishAnswer(selection("2"));

        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());

        var climateTag = ArgumentCaptor.forClass(String.class);
        verify(teaMapper).selectAiContinuationTea(eq(8L), eq("NONE"), eq(List.of(1L)), any(), any(), any(),
                anyBoolean(), climateTag.capture(), any(), any(), any(), any(), anyBoolean());
        assertThat(climateTag.getValue()).isNull();
        assertThat(result.sources()).doesNotContain(AiAnswerSource.LOCAL_WEATHER);
        verify(deepSeekClient).stream(any(), argThat(prompt -> prompt.contains("未提供有效天气")
                && !prompt.contains("当前天气：泉州市") && !prompt.contains("10℃")), anyInt(), any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"fallback,true", "fallback,false", "stale_cache,true", "stale_cache,false"})
    void favoriteRecommendationNeverUsesDowngradedWeather(String source, boolean supportsSources) {
        var request = confirmedWeatherRequest("推荐没收藏过的茶", "favorite-weather", supportsSources, List.of());
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(IN_SCOPE,
                RECOMMEND, null, request.message(), 1, FavoriteMode.EXCLUDE_EVER, RecommendationAction.NEW,
                null, null));
        when(weatherService.getWeatherForChat("泉州市", null, null)).thenReturn(measuredWeather(source));
        when(teaMapper.selectFavoriteAwareTea(eq(8L), eq("EXCLUDE_EVER"), any(), any(), any(), any(), any(),
                any(), anyBoolean())).thenReturn(List.of(cardTea(2L, "铁观音")));
        publishAnswer(selection("2"));

        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());

        var climateTag = ArgumentCaptor.forClass(String.class);
        verify(teaMapper).selectFavoriteAwareTea(eq(8L), eq("EXCLUDE_EVER"), any(), climateTag.capture(), any(), any(),
                any(), any(), anyBoolean());
        assertThat(climateTag.getValue()).isNull();
        assertThat(result.sources()).doesNotContain(AiAnswerSource.LOCAL_WEATHER);
        verify(deepSeekClient).stream(any(), argThat(prompt -> prompt.contains("未提供有效天气")
                && !prompt.contains("当前天气：泉州市") && !prompt.contains("10℃")), anyInt(), any());
    }

    private AiChatRequest recRequest(String message, String requestId) {
        return new AiChatRequest(message, "泉州市", null, null, requestId, List.of(), false, true);
    }

    private static String selection(String ids) {
        return "<recommend>{\"teaIds\":[" + ids + "]}</recommend>";
    }

    @Test
    void twoRequestedTypesUseUniqueEnabledCandidatesOnly() {
        var request = recRequest("推荐两种茶", "recommend-two");
        Tea disabled = cardTea(4L, "红茶");
        disabled.setEnabled(0);
        stubRecommendation(2, request.message(), List.of(disabled, cardTea(1L, "龙井"),
                cardTea(2L, "碧螺春"), cardTea(3L, "白茶")),
                "不选红茶，推荐龙井和碧螺春。白茶下次再试。", selection("4,99,1,1,2,3"));
        var result = service.stream(8L, request, ignored -> {}, System.nanoTime());
        assertThat(result.recommendCards()).extracting(AiChatTeaCard::name).containsExactly("龙井", "碧螺春");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"", "<recommend>{", "<recommend>{\"teaIds\":[]}</recommend>"})
    void noSelectionPreservesVisibleTextWithoutGuessingOrRefunding(String metadata) {
        var request = recRequest("推荐一款茶", "recommend-none");
        String text = "龙井和碧螺春都不符合你的要求。";
        stubRecommendation(request.message(), List.of(cardTea(1L, "龙井"), cardTea(2L, "碧螺春")), text, metadata);
        StringBuilder visible = new StringBuilder();
        assertThat(service.stream(8L, request, visible::append, System.nanoTime())).isNull();
        assertThat(visible.toString()).isEqualTo(text);
        verify(refunds, never()).refundNow(anyLong());
    }

    @Test
    void metadataAloneDoesNotCountAsAnswer() {
        var request = recRequest("推荐一款茶", "recommend-missing");
        stubRecommendation(request.message(), List.of(cardTea(1L, "龙井")), selection("1"));
        StringBuilder visible = new StringBuilder();
        assertThatThrownBy(() -> service.stream(8L, request, visible::append, System.nanoTime()))
                .isInstanceOfSatisfying(DeepSeekException.class, e -> assertThat(e.reason).isEqualTo("EMPTY_RESPONSE"));
        assertThat(visible.toString()).isEmpty();
        verify(refunds).refundNow(SETTLEMENT_ID);
    }

    private void stubRecommendation(String message, List<Tea> candidates, String... answerChunks) {
        stubRecommendation(1, message, candidates, answerChunks);
    }

    private void stubRecommendation(int count, String message, List<Tea> candidates, String... answerChunks) {
        when(classifier.classify(any(), any())).thenReturn(new TeaQuestionClassifier.Result(
                IN_SCOPE, RECOMMEND, null, message, count));
        when(questionnaireMapper.selectOne(any())).thenReturn(questionnaire());
        when(weatherService.getPublicWeather("泉州市", null, null)).thenReturn(weather());
        when(teaMapper.findEnabledNamesInQuestion(any())).thenReturn(List.of());
        when(teaMapper.selectTopRankedEnabledTea(any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(candidates);
        publishAnswer(answerChunks);
    }

    private void publishAnswer(String... chunks) {
        doAnswer(invocation -> {
            Consumer<String> onDelta = invocation.getArgument(3);
            for (String chunk : chunks) onDelta.accept(chunk);
            return null;
        }).when(deepSeekClient).stream(any(), any(), anyInt(), any());
    }

    private Tea cardTea(long id, String name) {
        Tea tea = greenTea(name, 85, 90);
        tea.setId(id);
        tea.setFlavorTags("[\"清香\",\"鲜爽\"]");
        tea.setCaffeine("中");
        tea.setImageUrl("/uploads/tea/" + id + ".png");
        return tea;
    }

    private AiChatResult adjustment(String q,String token,StringBuilder text) {
        org.springframework.test.util.ReflectionTestUtils.setField(service,"sessionSecret","test-key");
        var request=new AiChatRequest(q,"泉州市",null,null,"reco-test",List.of(),true,true,true,true,false,List.of(),true,token);
        return service.stream(7L,request,text::append,System.nanoTime());
    }

    @Test void untriedTeaUsesPersonalRecordsBeforeRankingAndKeepsFilterForFollowUps() {
        when(teaMapper.findRecordedTeaIds(7L)).thenReturn(List.of(13L));
        when(teaMapper.selectAiContinuationTea(eq(7L), eq("NONE"), eq(List.of(13L)), any(),
                any(), any(), anyBoolean(), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(List.of(cardTea(1L, "龙井"), cardTea(2L, "碧螺春")));
        publishAnswer(selection("1,2"));
        var response = adjustment("给我推荐一些我没尝试过的茶", null, new StringBuilder());
        assertThat(response.recommendCards()).extracting("teaId").containsExactly(1L, 2L);
        assertThat(response.sources()).contains(AiAnswerSource.USER_TEA_RECORDS);
        verifyNoInteractions(classifier);
        var saved = RecommendationSession.read(mapper, "test-key", 7, response.recommendationState(), List.of());
        assertThat(saved.direct("还有其他选择吗？").state().filter().untried()).isTrue();
        assertThat(saved.direct("推荐我没收藏过的茶")).isNull();
    }

    @Test void unseenTeaFollowUpExcludesFavoriteHistoryAndTastingRecordsTogether() {
        var filter = new RecommendationSession.Filter("青茶", "清淡", FavoriteMode.NONE, false, false,
                "铁观音", List.of(), List.of(), 2);
        var previous = RecommendationSession.State.start(7L, List.of()).update(filter, List.of(5L), List.of());
        var token = RecommendationSession.encode(mapper, "test-key", previous);
        when(classifier.changes(anyString(), any(), anyBoolean()))
                .thenThrow(new DeepSeekException("INVALID_CLASSIFICATION", "模拟无效分类"));
        when(teaMapper.findRecordedTeaIds(7L)).thenReturn(List.of(13L));
        var candidate = cardTea(1L, "清香乌龙");
        candidate.setCategory("青茶");
        candidate.setSuitableStrength("清淡");
        when(teaMapper.selectAiContinuationTea(eq(7L), eq("EXCLUDE_EVER"), eq(List.of(13L, 5L)),
                eq(List.of()), eq("青茶"), eq("清淡"), anyBoolean(), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(List.of(candidate));
        publishAnswer(selection("1"));

        var text = new StringBuilder();
        var response = adjustment("有没有我没收藏或记录过的", token, text);

        assertThat(response.recommendCards()).extracting("teaId").containsExactly(1L);
        assertThat(text).contains("未被你收藏过，也未出现在你的品茶记录中");
        var saved = RecommendationSession.read(mapper, "test-key", 7L, response.recommendationState(), List.of());
        var next = saved.direct("还有其他选择吗？").state().filter();
        assertThat(next.favorite()).isEqualTo(FavoriteMode.EXCLUDE_EVER);
        assertThat(next.untried()).isTrue();
        verifyNoInteractions(classifier);
    }

    @Test void otherChoicesFollowUpKeepsConditionsAndSkipsPreviouslyRecommendedTea() {
        var filter = new RecommendationSession.Filter("红茶", "清淡", FavoriteMode.EXCLUDE_EVER,
                false, true, "金骏眉", List.of(), List.of("花香"), 1);
        var state = RecommendationSession.State.start(7, List.of(3L)).update(filter, List.of(), List.of());
        var tea = cardTea(4L, "祁门红茶");
        tea.setCategory("红茶");
        tea.setSuitableStrength("清淡");
        when(teaMapper.findEnabledByNameFragment("金骏眉")).thenReturn(List.of(cardTea(5L, "金骏眉")));
        when(teaMapper.selectAiContinuationTea(eq(7L), eq("EXCLUDE_EVER"), eq(List.of(5L, 3L)), any(),
                eq("红茶"), eq("清淡"), anyBoolean(), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(List.of(tea));
        publishAnswer(selection("4"));

        var response = adjustment("除了金骏眉，还有其他符合刚才需求的茶吗？",
                RecommendationSession.encode(mapper, "test-key", state), new StringBuilder());

        assertThat(response.recommendCards()).extracting("teaId").containsExactly(4L);
        verifyNoInteractions(classifier);
        verify(deepSeekClient).stream(anyString(), contains("花香"), anyInt(), any());
        var updated = RecommendationSession.read(mapper, "test-key", 7, response.recommendationState(), List.of());
        assertThat(updated.filter().name()).isNull();
        assertThat(updated.filter().soft()).containsExactly("花香");
        assertThat(updated.seen()).containsExactly(3L, 4L);
    }

    @Test void noMatchDoesNotInventTeaOrSuggestImpossibleOptions() {
        var filter=new RecommendationSession.Filter("红茶","清淡",FavoriteMode.EXCLUDE_EVER,false,false,
                null,List.of(),List.of("花香"),1);
        var state=RecommendationSession.State.start(7,List.of(1L)).update(filter,List.of(),List.of());
        var text=new StringBuilder();
        var response=adjustment("改成适中",RecommendationSession.encode(mapper,"test-key",state),text);
        assertThat(response.followUps()).isEmpty();
        assertThat(response.recommendCards()).isEmpty();
        assertThat(text.toString()).contains("没有候选");
        verifyNoInteractions(deepSeekClient);
    }

    @Test void rejectedCandidatesExcludedBeforeRanking() {
        var filter=new RecommendationSession.Filter("绿茶","清淡",FavoriteMode.EXCLUDE_EVER,false,false,
                null,List.of(),List.of("花香"),1);
        var state=RecommendationSession.State.start(7,List.of()).update(filter,List.of(),List.of());
        var twelve=java.util.stream.LongStream.rangeClosed(1,12).mapToObj(i->{
            var tea=cardTea(i,"茶"+i);
            tea.setEnabled(1);
            tea.setSuitableStrength("适中");
            return tea;
        }).toList();
        var next=cardTea(13L,"第十三款");
        next.setSuitableStrength("适中");
        next.setEnabled(1);
        when(teaMapper.selectAiContinuationTea(eq(7L),any(),any(),any(),eq("绿茶"),eq("适中"),
                anyBoolean(),any(),any(),any(),any(),any(),anyBoolean())).thenAnswer(call->{
            List<Long> excluded=call.getArgument(2);
            return excluded.size()==12 && "NONE".equals(call.getArgument(1)) ? List.of(next) : twelve;
        });
        publishAnswer(selection(""));
        var response=adjustment("改成适中",RecommendationSession.encode(mapper,"test-key",state),new StringBuilder());
        assertThat(response.followUps()).extracting("label").containsExactly("允许推荐已收藏茶叶");
        publishAnswer(selection("13"));
        var confirmed=adjustment("可以",response.recommendationState(),new StringBuilder());
        assertThat(confirmed.recommendCards()).extracting("teaId").containsExactly(13L);
    }

    @Test void overLimitBeforeFirstDelta() {
        var f=new RecommendationSession.Filter(null,null,FavoriteMode.NONE,false,false,null,List.of(),
                List.of("香".repeat(3400)),1);
        var state=RecommendationSession.State.start(7,List.of()).update(f,List.of(),List.of());
        var token=RecommendationSession.encode(mapper,"test-key",state);
        var b=new TeaQuestionClassifier.Result(IN_SCOPE,RECOMMEND,null,"添加偏好",1,FavoriteMode.NONE,RecommendationAction.REFINE,null,null);
        String q="甜".repeat(900);
        when(classifier.changes(q,List.of(),true)).thenReturn(new RecommendationSession.Change(b,Map.of("soft",q),q));
        var text=new StringBuilder();
        assertThatThrownBy(()->adjustment(q,token,text)).isInstanceOf(BizException.class)
                .satisfies(e->assertThat(AiChatError.from((Exception)e)).isEqualTo(AiChatError.RECOMMENDATION_LIMIT));
        assertThat(text.toString()).isEmpty();
        verify(refunds).refundNow(SETTLEMENT_ID);
    }

    @Test void invalidSnapshotIsRejectedBeforeCharge() {
        assertThatThrownBy(()->adjustment("龙井怎么泡","bad-token",new StringBuilder()))
                .isInstanceOf(BizException.class).satisfies(e->assertThat(AiChatError.from((Exception)e))
                        .isEqualTo(AiChatError.RECOMMENDATION_EXPIRED));
        verifyNoInteractions(settlements,deepSeekClient);
    }

    @Test void repeatedCandidateOnlyReturnedAfterConsent() {
        var filter=new RecommendationSession.Filter("绿茶","清淡",FavoriteMode.EXCLUDE_EVER,false,false,
                "龙井",List.of(),List.of(),1);
        var state=RecommendationSession.State.start(7,List.of(3L)).update(filter,List.of(),List.of());
        var tea=cardTea(3L,"龙井");
        tea.setSuitableStrength("适中");
        tea.setEnabled(1);
        when(teaMapper.findEnabledByNameFragment("龙井")).thenReturn(List.of(tea));
        when(teaMapper.selectAiContinuationTea(eq(7L),eq("EXCLUDE_EVER"),any(),eq(List.of(3L)),eq("绿茶"),
                eq("适中"),anyBoolean(),any(),any(),any(),any(),any(),anyBoolean())).thenReturn(List.of(tea));
        var first=adjustment("改成适中",RecommendationSession.encode(mapper,"test-key",state),new StringBuilder());
        assertThat(first.followUps()).extracting("label").containsExactly("允许重复推荐");
        assertThat(first.recommendCards()).isEmpty();
        publishAnswer(selection("3"));
        var second=adjustment("可以",first.recommendationState(),new StringBuilder());
        assertThat(second.recommendCards()).hasSize(1);
    }
}
