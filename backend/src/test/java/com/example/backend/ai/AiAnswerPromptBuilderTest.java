package com.example.backend.ai;

import com.example.backend.ai.TeaQuestionClassifier.Intent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class AiAnswerPromptBuilderTest {
    @ParameterizedTest
    @CsvSource({
            "BREW_GUIDE,冲泡方法,冲泡指南",
            "TEA_INFO,茶叶知识,茶名 · 茶叶知识",
            "TEAWARE,茶具使用,操作步骤",
            "RECOMMEND,茶叶推荐,今日荐茶",
            "GENERAL,普通茶相关问题,不强制使用固定模板"
    })
    void includesOnlyTheSelectedFormatAndRetainsSharedRules(Intent intent, String type, String detail) {
        String prompt = AiAnswerPromptBuilder.build(intent);

        assertThat(prompt.lines().filter(line -> line.startsWith("【当前回答类型：")))
                .containsExactly("【当前回答类型：" + type + "】");
        assertThat(prompt).contains(detail, "一盏茗", "只答所问的参数", "不重复上一轮",
                "明确比较多款茶时", "不混用冲泡参数", "即使没有茶名，也应直接回答",
                "不虚构茶叶资料", "只推荐本次茶库中的茶", "不泄露密钥", "不要诊断疾病",
                "纯文本", "用户明确要求详细说明时");
    }

    @Test
    void missingIntentUsesGeneralFormat() {
        assertThat(AiAnswerPromptBuilder.build(null)).isEqualTo(AiAnswerPromptBuilder.build(Intent.GENERAL));
    }
}
