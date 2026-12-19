package com.example.backend.ai;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class AiRecommendStreamParserTest {
    private final JsonMapper mapper = new JsonMapper();

    @Test
    void hidesMetadataAtEveryChunkBoundary() {
        String body = "预算 < 100 元，水温<90℃，推荐龙井。";
        String answer = body + "<recommend>{\"teaIds\":[2,1,2]}</recommend>\n";
        for (int i = 0; i <= answer.length(); i++) {
            var parser = new AiRecommendStreamParser();
            var visible = new StringBuilder();
            parser.accept(answer.substring(0, i), visible::append);
            parser.accept(answer.substring(i), visible::append);
            assertThat(visible.toString()).isEqualTo(body);
            assertThat(parser.ids(mapper)).containsExactly(2L, 1L);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"teaIds\":[1]}", "<rec", "<recommend>{}</recommend>",
            "<recommend>{\"teaIds\":[\"1\"]}</recommend>", "<recommend>{\"teaIds\":[1]}{}</recommend>",
            "<recommend>{\"teaIds\":[1],\"teaIds\":[2]}</recommend>", "<recommend>{\"teaIds\":[1]}</recommend>extra"})
    void malformedSuffixIsHiddenAndRejected(String suffix) {
        var parser = new AiRecommendStreamParser();
        var visible = new StringBuilder();
        for (char c : ("推荐龙井。" + suffix).toCharArray()) parser.accept(String.valueOf(c), visible::append);
        assertThat(visible.toString()).isEqualTo("推荐龙井。");
        assertThat(parser.ids(mapper)).isEmpty();
    }
}
