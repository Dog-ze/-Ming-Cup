package com.example.backend.ai;

import com.example.backend.ai.vo.AiChatBrewCard;
import com.example.backend.ai.vo.AiChatTeaCard;
import com.example.backend.ai.vo.AiFollowUp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static com.example.backend.ai.TeaQuestionClassifier.*;
import static com.example.backend.ai.TeaQuestionClassifier.Intent.*;
import static org.assertj.core.api.Assertions.assertThat;

class AiFollowUpBuilderTest {
    @ParameterizedTest
    @CsvSource({
            "BREW_GUIDE,龙井,龙井怎么泡？,龙井可以泡几次？",
            "TEA_INFO,铁观音,铁观音是什么茶？,铁观音的口感怎么样？",
            "GENERAL,龙井,龙井怎么保存？,龙井可以保存多久？",
            "TEAWARE,,紫砂壶怎么清洗？,紫砂壶应该怎么保养？",
            "TEAWARE,,盖碗怎么挑选？,盖碗怎么拿才不烫手？",
            "TEAWARE,,玻璃杯怎么清洗？,玻璃杯适合泡什么茶？"
    })
    void matchesTemplates(Intent intent, String name, String query, String expected) {
        var items = AiFollowUpBuilder.build(new Result(Scope.IN_SCOPE, intent, name, query),
                query, List.of(), null, List.of());
        assertThat(items).hasSizeBetween(2, 3);
        assertThat(items.get(0).question()).isEqualTo(expected);
        assertThat(items).extracting(AiFollowUp::label).doesNotHaveDuplicates();
    }

    @Test
    void filtersCurrentTopicAndUserHistoryButKeepsAssistantMentions() {
        var result = new Result(Scope.IN_SCOPE, BREW_GUIDE, "龙井", "龙井能泡几遍？");
        var items = AiFollowUpBuilder.build(result, result.query(), List.of(
                new Turn(Role.user, "西湖龙井适合冷泡吗?"),
                new Turn(Role.assistant, "西湖龙井为什么泡出来会苦？")),
                new AiChatBrewCard("西湖龙井", 85, 90), List.of());
        assertThat(items).extracting(AiFollowUp::label).containsExactly("为什么会苦？", "需要洗茶吗？", "放多少茶叶？");
        assertThat(items).allMatch(item -> item.question().startsWith("西湖龙井"));
    }

    @Test
    void noFollowUpsOutsideScopeOrForUnclearQuestions() {
        for (var result : List.of(new Result(Scope.OUT_OF_SCOPE, null, null, null),
                new Result(Scope.UNCLEAR, null, null, null))) {
            assertThat(AiFollowUpBuilder.build(result, result.query(), List.of(), null, List.of())).isEmpty();
        }
    }

    @ParameterizedTest
    @CsvSource({
            "RECOMMEND,推荐两款绿茶,还有其他选择吗？",
            "BREW_GUIDE,怎么泡才不苦？,水温怎么控制？",
            "BREW_GUIDE,龙井和碧螺春怎么泡？,冲泡方法有什么区别？",
            "TEA_INFO,茶叶有哪些种类？,不同茶类有什么区别？",
            "TEAWARE,盖碗和紫砂壶怎么清洗？,不同茶具怎么保养？",
            "GENERAL,茶文化,新手怎么选茶？"
    })
    void missingTargetGetsUsefulQuestionsWithoutGuessing(Intent intent, String query, String expected) {
        var items = AiFollowUpBuilder.build(new Result(Scope.IN_SCOPE, intent, null, query),
                query, List.of(), null, null);
        assertThat(items).hasSizeBetween(2, 3);
        assertThat(items).extracting(AiFollowUp::label).contains(expected).doesNotHaveDuplicates();
        assertThat(items).noneMatch(item -> item.question().matches(".*(龙井|碧螺春|null|刚才推荐的茶).*"));
    }

    @Test
    void fallbackFiltersHistoryAndCurrentTopic() {
        String query = "冲泡时水温怎么控制？";
        var items = AiFollowUpBuilder.build(new Result(Scope.IN_SCOPE, BREW_GUIDE, null, query),
                query, List.of(new Turn(Role.user, "投茶量多少合适?")), null, List.of());
        assertThat(items).isNotEmpty().extracting(AiFollowUp::label)
                .doesNotContain("水温怎么控制？", "投茶量多少合适？");
    }

    @Test
    void mixedQuestionKeepsSpecificQuestionsWithoutBrewCard() {
        String query = "西湖龙井好喝吗？怎么泡？泡多久";
        var items = AiFollowUpBuilder.build(new Result(Scope.IN_SCOPE, TEA_INFO, "西湖龙井", query),
                query, List.of(), null, List.of());
        assertThat(items).isNotEmpty().allMatch(item -> item.question().contains("西湖龙井"));
        assertThat(items).extracting(AiFollowUp::label).doesNotContain("怎么冲泡？", "口感怎么样？");
    }

    @Test
    void multipleCardsUseComparisonQuestions() {
        var result = new Result(Scope.IN_SCOPE, RECOMMEND, null, "推荐两款绿茶", 2);
        var cards = List.of(new AiChatTeaCard(1L, "龙井", null, null, null, null, null, null),
                new AiChatTeaCard(2L, "碧螺春", null, null, null, null, null, null));
        assertThat(AiFollowUpBuilder.build(result, result.query(), List.of(), null, cards))
                .extracting(AiFollowUp::label).containsExactly("哪款更清淡？", "有什么区别？", "还有其他选择吗？");
    }
}
