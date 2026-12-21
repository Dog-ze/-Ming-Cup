package com.example.backend.ai;

import com.example.backend.common.BizException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class DeepSeekStreamTest {
    private static final String TEXT = "data: {\"choices\":[{\"delta\":{\"content\":\"茶汤\"}}]}\n\n";
    private static final String DONE = "data: [DONE]\n\n";
    private final List<String> chunks = new ArrayList<>();

    private void stream(String body) {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var config = new AiProperties();
        config.setBaseUrl("http://tea.test");
        config.setApiKey("test");
        config.setModel("test");
        server.expect(requestTo("http://tea.test/chat/completions"))
                .andExpect(jsonPath("$.thinking.type").value("disabled"))
                .andRespond(withSuccess(body, MediaType.TEXT_EVENT_STREAM));
        new DeepSeekClient(builder.build(), config, new JsonMapper()).stream("system", "question", 200, chunks::add);
    }

    @Test
    void classificationRejectsTruncationBeforeParsingContent() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var config = new AiProperties();
        config.setBaseUrl("http://tea.test");
        config.setApiKey("test");
        config.setModel("deepseek-flash");
        var client = new DeepSeekClient(builder.build(), config, new JsonMapper());
        server.expect(requestTo("http://tea.test/chat/completions"))
                .andExpect(jsonPath("$.thinking.type").value("disabled"))
                .andRespond(withSuccess("""
                        {"choices":[{"finish_reason":"length","message":{"content":""}}],
                         "usage":{"completion_tokens":1200,"completion_tokens_details":{"reasoning_tokens":1200}}}
                        """, MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.complete("system", "question", 1200))
                .isInstanceOfSatisfying(DeepSeekException.class, error -> {
                    assertThat(error.reason).isEqualTo("INCOMPLETE_ANSWER");
                    assertThat(error.finishReason).isEqualTo("length");
                });
        server.verify();
    }

    @Test
    void acceptsTextAndExplicitCompletion() {
        stream(": keep-alive\n\n" + TEXT + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n" + DONE);
        assertThat(chunks).containsExactly("茶汤");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n",
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"length\"}]}\n\n" + DONE,
            "data: {\"error\":{\"message\":\"upstream error\"}}\n\n" + DONE})
    void reportsPartialAnswerAsFailed(String tail) {
        assertThatThrownBy(() -> stream(TEXT + tail)).isInstanceOf(BizException.class);
        assertThat(chunks).containsExactly("茶汤");
    }

    @Test
    void preservesLengthForDiagnosticsAndRetry() {
        assertThatThrownBy(() -> stream("data: {\"choices\":[{\"finish_reason\":\"length\"}]}\n\n" + DONE))
                .isInstanceOfSatisfying(DeepSeekException.class, e -> {
                    assertThat(e.finishReason).isEqualTo("length");
                    assertThat(e.errorType).contains("finish_reason=length");
                });
        assertThat(DeepSeekException.incomplete("private text").errorType).doesNotContain("private text");
    }

    @Test
    void rejectsDoneWithoutAnyAnswer() {
        assertThatThrownBy(() -> stream(DONE)).isInstanceOf(BizException.class);
        assertThat(chunks).isEmpty();
    }
}
