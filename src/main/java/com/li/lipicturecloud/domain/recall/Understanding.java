package com.li.lipicturecloud.domain.recall;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

public record Understanding(String text, String app, String visual, String summary, List<String> keywords) {
    private static final Pattern CONTROLS = Pattern.compile("\\p{Cc}");

    public Understanding {
        text = cut(text, 8000);
        app = cut(app, 128);
        visual = cut(visual, 512);
        summary = cut(summary, 512);
        keywords = keywords == null ? List.of()
                : keywords.stream().filter(Objects::nonNull)
                        .map(k -> cut(CONTROLS.matcher(k).replaceAll(""), 32))
                        .filter(k -> !k.isEmpty()).limit(12).toList();
    }
    private static String cut(String value, int max) {
        if (value == null) return "";
        String v = value.strip();
        return v.codePointCount(0, v.length()) <= max ? v : v.substring(0, v.offsetByCodePoints(0, max));
    }
}
