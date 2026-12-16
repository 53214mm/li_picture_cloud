package com.li.lipicturecloud.application.recall;

import java.util.Locale;
import java.util.Set;

public final class PageEvidence {
    private PageEvidence() {}
    public static String of(String text,String fallback,Set<String> terms) {
        if (text == null || text.isBlank()) return prefix(fallback);
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.length() != text.length()) lower = text;
        int best = -1, score = 0;
        for (String term : terms) {
            int pos = lower.indexOf(term);
            if (pos < 0) continue;
            String window = lower.substring(Math.max(0,pos-30), Math.min(lower.length(),pos+60));
            int hits = (int)terms.stream().filter(window::contains).count();
            if (hits > score || (hits == score && pos < best)) { score=hits; best=pos; }
        }
        if (best < 0) return prefix(text);
        int start = Math.max(0,best-30), end = Math.min(text.length(),best+60);
        if (start > 0 && Character.isLowSurrogate(text.charAt(start))) start--;
        if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) end++;
        return (start>0?"…":"")+text.substring(start,end)+(end<text.length()?"…":"");
    }
    private static String prefix(String s) {
        if (s == null) return "";
        return s.substring(0,s.offsetByCodePoints(0,Math.min(80,s.codePointCount(0,s.length()))));
    }
}
