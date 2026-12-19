package com.example.backend.ai;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/** 每次回答独立解析。标记可能跨越任意多个流式片段，未确认的内容不能提前推给客户端。 */
final class AiRecommendStreamParser {
    private static final String OPEN = "<recommend>";
    private static final String CLOSE = "</recommend>";
    private static final int MAX_SUFFIX = 1024;
    private final StringBuilder body = new StringBuilder();
    private final StringBuilder suffix = new StringBuilder();
    private boolean overflow;

    void accept(String chunk, Consumer<String> send) {
        if (overflow) return;
        StringBuilder visible = new StringBuilder();
        for (int i = 0; i < chunk.length(); i++) {
            char c = chunk.charAt(i);
            // 小于号也可能是预算或温度的一部分。
            if (suffix.length() == 1 && suffix.charAt(0) == '<'
                    && (Character.isDigit(c) || Character.isWhitespace(c) || c == '=')) {
                visible.append('<');
                suffix.setLength(0);
            }
            if (suffix.isEmpty() && c != '<' && c != '{') {
                visible.append(c);
            } else if (suffix.length() < MAX_SUFFIX) {
                suffix.append(c);
            } else {
                overflow = true;
                break;
            }
        }
        if (!visible.isEmpty()) {
            body.append(visible);
            send.accept(visible.toString());
        }
    }

    String body() {
        return body.toString();
    }

    List<Long> ids(ObjectMapper mapper) {
        return selection(mapper).orElseGet(List::of);
    }

    Optional<List<Long>> selection(ObjectMapper mapper) {
        String data = suffix.toString().strip();
        if (overflow || !data.startsWith(OPEN) || !data.endsWith(CLOSE)) return Optional.empty();
        try {
            JsonNode root = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                    .readTree(data.substring(OPEN.length(), data.length() - CLOSE.length()));
            if (root == null || !root.isObject() || root.size() != 1 || !root.path("teaIds").isArray()) {
                return Optional.empty();
            }
            var ids = new LinkedHashSet<Long>();
            for (JsonNode id : root.get("teaIds")) {
                if (!id.isIntegralNumber() || !id.canConvertToLong() || id.asLong() <= 0) return Optional.empty();
                ids.add(id.asLong());
            }
            return Optional.of(List.copyOf(ids));
        } catch (JacksonException malformed) {
            // 附加数据损坏时仍保留正常的文字回答。
            return Optional.empty();
        }
    }
}
