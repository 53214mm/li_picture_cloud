package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.Understanding;

public final class RecallDocuments {
    private RecallDocuments() { }
    public static String describe(Understanding u) {
        if (u.summary().isEmpty() && u.app().isEmpty() && u.visual().isEmpty()) {
            String t = u.text().isEmpty() ? "（空白截图）" : u.text();
            return prefix(t, 500);
        }
        return u.summary() + "\n软件：" + u.app() + "\n画面：" + u.visual() + "\n关键词：" + String.join("、", u.keywords());
    }
    public static String textForVector(Understanding u) {
        String t = !u.text().isEmpty() ? u.text() : !u.summary().isEmpty() ? u.summary() : "（空白截图）";
        return prefix(t, 2000);
    }
    public static String fullText(Understanding u) {
        return String.join(" ", u.summary(), u.app(), u.visual(), String.join(" ", u.keywords()), u.text());
    }
    private static String prefix(String value, int max) {
        return value.codePointCount(0, value.length()) <= max ? value : value.substring(0, value.offsetByCodePoints(0, max));
    }
}
