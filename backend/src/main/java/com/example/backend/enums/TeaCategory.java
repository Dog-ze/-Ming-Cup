package com.example.backend.enums;

import java.util.*;
import java.util.stream.Collectors;

public enum TeaCategory {
    GREEN("绿茶"), WHITE("白茶"), YELLOW("黄茶"), OOLONG("青茶"), RED("红茶"), DARK("黑茶"), HERBAL("花草");
    public final String label;
    TeaCategory(String label) { this.label = label; }
    public static final Set<String> LABELS = Arrays.stream(values()).map(v -> v.label)
            .collect(Collectors.toUnmodifiableSet());
    public static String normalize(String value) {
        if ("乌龙茶".equals(value)) return OOLONG.label;
        if ("花茶".equals(value)) return HERBAL.label;
        return value;
    }
}

