package com.example.backend.ai;

import com.example.backend.common.BizException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TeaQuestionClassifierTest {
    private final DeepSeekClient client = mock(DeepSeekClient.class);
    private final TeaQuestionClassifier classifier = new TeaQuestionClassifier(client, new JsonMapper());
    private static final String BREW = """
            {"scope":"IN_SCOPE","intent":"BREW_GUIDE","teaName":"西湖龙井","query":"西湖龙井用多少度的水？"}
            """;

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "给我推荐一下适合我的茶叶,1", "推荐一些适合我的茶叶,3"})
    void clearPersonalizedRecommendationDoesNotDependOnModelClassification(String question, int count) {
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn("{}");

        var result = classifier.classify(question, List.of());

        assertThat(result.scope()).isEqualTo(TeaQuestionClassifier.Scope.IN_SCOPE);
        assertThat(result.intent()).isEqualTo(TeaQuestionClassifier.Intent.RECOMMEND);
        assertThat(result.recommendCount()).isEqualTo(count);
        assertThat(result.query()).isEqualTo(question);
        verifyNoInteractions(client);
    }

    @Test void alternativeKeepsExplicitPreviousFavoriteConstraintEvenIfModelOmitsIt() {
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn("""
                {"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":null,"query":"推荐其他茶叶","recommendCount":1,"favoriteMode":"NONE","recommendationAction":"ALTERNATIVE","requiredCategory":null,"requiredStrength":null}
                """);
        var result = classifier.classify("还有其他的吗？", List.of(
                new TeaQuestionClassifier.Turn(TeaQuestionClassifier.Role.user, "推荐我从未收藏过的茶叶"),
                new TeaQuestionClassifier.Turn(TeaQuestionClassifier.Role.assistant, "推荐白牡丹")));
        assertThat(result.favoriteMode()).isEqualTo(FavoriteMode.EXCLUDE_EVER);
        assertThat(result.recommendationAction()).isEqualTo(RecommendationAction.ALTERNATIVE);
    }

    @Test void changeCategoryKeepsStrengthRequirement() {
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn("""
                {"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":null,"query":"推荐清淡的红茶","recommendCount":1,"favoriteMode":"EXCLUDE_EVER","recommendationAction":"ALTERNATIVE","requiredCategory":"红茶","requiredStrength":"清淡"}
                """);
        var result = classifier.classify("换成红茶呢？", List.of(
                new TeaQuestionClassifier.Turn(TeaQuestionClassifier.Role.user, "推荐清淡且从未收藏过的白茶"),
                new TeaQuestionClassifier.Turn(TeaQuestionClassifier.Role.assistant, "推荐白牡丹")));
        assertThat(result.requiredCategory()).isEqualTo("红茶");
        assertThat(result.requiredStrength()).isEqualTo("清淡");
        assertThat(result.favoriteMode()).isEqualTo(FavoriteMode.EXCLUDE_EVER);
    }

    @Test void explicitReleasePreservesOtherFields() {
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn("""
                {"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":null,"query":"推荐清淡红茶，收藏过的也可","recommendCount":1,"favoriteMode":"EXCLUDE_EVER","recommendationAction":"REFINE","requiredCategory":"红茶","requiredStrength":"清淡"}
                """);
        var result = classifier.classify("收藏过的也可以。", List.of());
        assertThat(result.favoriteMode()).isEqualTo(FavoriteMode.NONE);
        assertThat(result.recommendationAction()).isEqualTo(RecommendationAction.REFINE);
        assertThat(result.requiredCategory()).isEqualTo("红茶");
        assertThat(result.requiredStrength()).isEqualTo("清淡");
    }

    @Test void invalidStructuredCategoryIsRejected() {
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn("""
                {"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":null,"query":"推荐茶","recommendCount":1,"favoriteMode":"NONE","recommendationAction":"NEW","requiredCategory":"不存在的类","requiredStrength":null}
                """);
        assertThatThrownBy(() -> classifier.classify("推荐茶", List.of())).isInstanceOf(BizException.class);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "我收藏了哪些茶,GENERAL,LIST", "分析我的收藏偏好,GENERAL,PROFILE",
            "从我的收藏中推荐一款,RECOMMEND,ONLY_CURRENT",
            "推荐目前没收藏的茶,RECOMMEND,EXCLUDE_CURRENT",
            "推荐我没收藏过的茶,RECOMMEND,EXCLUDE_EVER",
            "根据我的收藏推荐类似茶,RECOMMEND,SIMILAR_NEW"})
    void parsesFavoriteModes(String question, String intent, String mode) {
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn("""
                {"scope":"IN_SCOPE","intent":"%s","teaName":null,"query":"%s","recommendCount":null,"favoriteMode":"%s"}
                """.formatted(intent, question, mode));
        assertThat(classifier.classify(question, List.of()).favoriteMode()).isEqualTo(FavoriteMode.valueOf(mode));
    }

    @Test void legacyClassificationCannotLoseExplicitNeverCollectedConstraint() {
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn("""
                {"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":null,"query":"推荐一款茶"}
                """);
        assertThat(classifier.classify("给我推荐一个我没收藏过的茶叶", List.of()).favoriteMode())
                .isEqualTo(FavoriteMode.EXCLUDE_EVER);
    }

    @Test void rejectsFavoriteModeForUnrelatedIntent() {
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn("""
                {"scope":"IN_SCOPE","intent":"BREW_GUIDE","teaName":null,"query":"怎么泡","recommendCount":null,"favoriteMode":"LIST"}
                """);
        assertThatThrownBy(() -> classifier.classify("怎么泡", List.of())).isInstanceOf(BizException.class);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"两种,2,2", "一款,1,1", "十款,10,3", "几款,3,3", "茶,null,1"})
    void readsRequestedCount(String quantity, String count, int expected) {
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn("""
                {"scope":"IN_SCOPE","intent":"RECOMMEND","teaName":null,"query":"推荐%s","recommendCount":%s}
                """.formatted(quantity, count));
        assertThat(classifier.classify("推荐" + quantity, List.of()).recommendCount()).isEqualTo(expected);
    }

    @Test
    void suppliesCurrentQuestionAndAssistantHistoryAndDecodesFollowUp() {
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn(BREW);
        var result = classifier.classify("那水温呢？", List.of(
                new TeaQuestionClassifier.Turn(TeaQuestionClassifier.Role.assistant, "可以试试西湖龙井")));
        verify(client).complete(anyString(), argThat(input -> input.contains("那水温呢？")
                && input.contains("assistant") && input.contains("可以试试西湖龙井")), anyInt());
        assertThat(result).isEqualTo(new TeaQuestionClassifier.Result(TeaQuestionClassifier.Scope.IN_SCOPE,
                TeaQuestionClassifier.Intent.BREW_GUIDE, "西湖龙井", "西湖龙井用多少度的水？"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"OUT_OF_SCOPE", "UNCLEAR"})
    void acceptsNullDetails(String scope) {
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn(
                "{\"scope\":\"" + scope + "\",\"intent\":null,\"teaName\":null,\"query\":null}");
        assertThat(classifier.classify("测试", List.of()).scope().name()).isEqualTo(scope);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "非 JSON", BREW + "{}",
            "{\"scope\":\"IN_SCOPE\",\"intent\":\"UNKNOWN\",\"teaName\":null,\"query\":\"怎么泡？\"}",
            "{\"scope\":\"UNCLEAR\",\"intent\":null,\"teaName\":null,\"query\":\"怎么泡？\"}"})
    void rejectsInvalidOutputWithoutInternalRetry(String output) {
        when(client.complete(anyString(), anyString(), anyInt())).thenReturn(output);
        assertThatThrownBy(() -> classifier.classify("怎么泡？", List.of())).isInstanceOf(BizException.class);
        verify(client).complete(anyString(), anyString(), anyInt());
    }
}
