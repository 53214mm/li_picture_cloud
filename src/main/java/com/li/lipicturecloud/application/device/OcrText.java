package com.li.lipicturecloud.application.device;

import java.text.Normalizer;
import java.util.regex.Pattern;

public final class OcrText {
    public static final int MAX_CHARS = 20_000;
    private static final Pattern CJK_GAP = Pattern.compile("(?<=[\\u4e00-\\u9fff])[ \\t\\u3000]+(?=[\\u4e00-\\u9fff])");
    // NFKC maps the full-width hyphen to ASCII. Horizontal space preserves OCR line boundaries.
    private static final Pattern DASH = Pattern.compile("(?<=[A-Za-z0-9])\\h*[—一-]\\h*(?=[A-Za-z0-9])");
    private static final Pattern SPACE_BEFORE_PUNCT = Pattern.compile("(?<=[A-Za-z0-9])\\h+(?=[.:,;)\\]])");

    private OcrText() {}

    public static String normalize(String raw) {
        if (raw == null) return "";
        String s = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        s = CJK_GAP.matcher(s).replaceAll("");
        s = DASH.matcher(s).replaceAll("-");
        s = SPACE_BEFORE_PUNCT.matcher(s).replaceAll("");
        if (s.length() <= MAX_CHARS) return s;
        int end = Character.isHighSurrogate(s.charAt(MAX_CHARS - 1)) ? MAX_CHARS - 1 : MAX_CHARS;
        return s.substring(0, end);
    }
}
