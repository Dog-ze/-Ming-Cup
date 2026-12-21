package com.example.backend.ai;

import com.example.backend.common.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

@Component
@Slf4j
@RequiredArgsConstructor
public class DeepSeekClient {
    @Qualifier("deepSeekRestClient")
    private final RestClient deepSeekRestClient;
    private final AiProperties aiProperties;
    private final ObjectMapper objectMapper;

    private Map<String, Object> requestBody(String systemPrompt, String userPrompt, int maxTokens, boolean stream) {
        ensureConfigured();
        // 思考和正文共享 max_tokens，短分类和流式问茶都需要把额度留给正文。
        return Map.of(
                "model", aiProperties.getModel(),
                "thinking", Map.of("type", "disabled"),
                "stream", stream,
                "temperature", 0.2,
                "max_tokens", maxTokens,
                "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", userPrompt)
                )
        );
    }

    public String complete(String systemPrompt, String userPrompt, int maxTokens) {
        var requestBody = requestBody(systemPrompt, userPrompt, maxTokens, false);
        try {
            Map<?, ?> response = deepSeekRestClient
                    .post()
                    .uri(aiProperties.getBaseUrl() + "/chat/completions")
                    .headers(headers -> headers.setBearerAuth(aiProperties.getApiKey()))
                    .body(requestBody)
                    .retrieve()
                    .body(Map.class);

            if (response == null || !(response.get("choices") instanceof List<?> choices)
                    || choices.isEmpty() || !(choices.get(0) instanceof Map<?, ?> first)) {
                logOutputFailure(response, "missing_choice", maxTokens);
                throw new DeepSeekException("EMPTY_RESPONSE", "AI 服务未返回有效内容");
            }

            Object finish = first.get("finish_reason");
            if (finish != null && !"stop".equals(finish)) {
                var failure = DeepSeekException.incomplete(finish);
                logOutputFailure(response, failure.finishReason, maxTokens);
                throw failure;
            }
            if (!(first.get("message") instanceof Map<?, ?> message)
                    || !(message.get("content") instanceof String content)
                    || content.isBlank() || "null".equals(content.trim())) {
                logOutputFailure(response, finish == null ? "missing_reason" : "stop", maxTokens);
                throw new DeepSeekException("EMPTY_RESPONSE", "AI 服务未返回有效内容");
            }

            return content.trim();
        } catch (BizException exception) {
            throw exception;
        } catch (Exception exception) {
            throw DeepSeekException.from(exception);
        }
    }

    private void logOutputFailure(Map<?, ?> response, String reason, int limit) {
        Map<?, ?> usage = response != null && response.get("usage") instanceof Map<?, ?> data ? data : Map.of();
        Map<?, ?> details = usage.get("completion_tokens_details") instanceof Map<?, ?> data ? data : Map.of();
        log.warn("AI_OUTPUT_FAILURE finish_reason={} max_tokens={} completion_tokens={} reasoning_tokens={}",
                reason, limit, usage.get("completion_tokens") instanceof Number total ? total.longValue() : null,
                details.get("reasoning_tokens") instanceof Number reasoning ? reasoning.longValue() : null);
    }

    /** 将 DeepSeek 返回的 SSE 文本增量交给调用方，不在这里保留完整回答。 */
    public void stream(String systemPrompt, String userPrompt, int maxTokens, Consumer<String> onDelta) {
        var requestBody = requestBody(systemPrompt, userPrompt, maxTokens, true);

        try {
            deepSeekRestClient.post()
                    .uri(aiProperties.getBaseUrl() + "/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.TEXT_EVENT_STREAM)
                    .headers(headers -> headers.setBearerAuth(aiProperties.getApiKey()))
                    .body(requestBody)
                    .exchange((request, response) -> {
                        if (!response.getStatusCode().is2xxSuccessful()) {
                            throw DeepSeekException.http(response.getStatusCode().value());
                        }
                        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                                response.getBody(), StandardCharsets.UTF_8))) {
                            boolean hasAnswer = false;
                            String line;
                            while ((line = reader.readLine()) != null) {
                                if (!line.startsWith("data:")) continue;
                                String payload = line.substring("data:".length()).trim();
                                if ("[DONE]".equals(payload)) {
                                    if (!hasAnswer) throw new DeepSeekException("EMPTY_RESPONSE", "AI 服务未返回有效内容");
                                    return null;
                                }
                                if (payload.isEmpty()) continue;
                                String text = readStreamText(payload);
                                if (StringUtils.hasText(text)) {
                                    onDelta.accept(text);
                                    hasAnswer = true;
                                }
                            }
                            throw new DeepSeekException("STREAM_INTERRUPTED", "AI 回答中断，请稍后重试");
                        }
                    });
        } catch (BizException exception) {
            throw exception;
        } catch (Exception exception) {
            throw DeepSeekException.from(exception);
        }
    }

    private String readStreamText(String payload) {
        try {
            Map<?, ?> event = objectMapper.readValue(payload, Map.class);
            if (event.get("error") != null) throw new DeepSeekException("STREAM_ERROR", "AI 回答中断，请稍后重试");
            List<?> choices = (List<?>) event.get("choices");
            if (choices == null || choices.isEmpty() || !(choices.get(0) instanceof Map<?, ?> first)) {
                return null;
            }
            Object finishReason = first.get("finish_reason");
            if (finishReason != null && !"stop".equals(finishReason)) {
                throw DeepSeekException.incomplete(finishReason);
            }
            Map<?, ?> delta = (Map<?, ?>) first.get("delta");
            Object content = delta == null ? null : delta.get("content");
            return content instanceof String text ? text : null;
        } catch (JacksonException exception) {
            throw new DeepSeekException("INVALID_RESPONSE", "AI 服务返回了无法识别的内容");
        }
    }

    private void ensureConfigured() {
        if (!StringUtils.hasText(aiProperties.getBaseUrl())
                || !StringUtils.hasText(aiProperties.getApiKey())
                || !StringUtils.hasText(aiProperties.getModel())) {
            throw new DeepSeekException("MISSING_CONFIG", "AI 服务尚未完成配置");
        }
    }
}
