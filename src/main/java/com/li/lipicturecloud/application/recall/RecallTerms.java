package com.li.lipicturecloud.application.recall;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class RecallTerms {
    private static final Pattern WORD = Pattern.compile("[a-z0-9_.\\-]{2,}");
    private static final Pattern CHINESE = Pattern.compile("[\\u4e00-\\u9fff]+");
    private RecallTerms() { }

    /** 与实验 search.terms() 一致：小写后取英文/数字词（≥2 字符）+ 中文连续两字。 */
    public static Set<String> of(String text) {
        if (text == null || text.isEmpty()) return Set.of();
        String lower = text.toLowerCase(Locale.ROOT);
        Set<String> terms = new LinkedHashSet<>();
        Matcher w = WORD.matcher(lower);
        while (w.find()) terms.add(w.group());
        Matcher c = CHINESE.matcher(lower);
        while (c.find()) {
            String run = c.group();
            for (int i = 0; i + 2 <= run.length(); i++) terms.add(run.substring(i, i + 2));
        }
        return Collections.unmodifiableSet(terms);
    }
}
