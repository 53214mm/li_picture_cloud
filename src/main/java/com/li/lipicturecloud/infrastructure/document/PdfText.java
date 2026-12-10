package com.li.lipicturecloud.infrastructure.document;

import java.util.regex.Pattern;

public final class PdfText {
    private static final Pattern HAN_BREAK = Pattern.compile("(?<=\\p{IsHan})[ \\t]*\\R[ \\t]*(?=\\p{IsHan})");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private PdfText() { }
    /** 中文之间的换行直接接上（否则跨行的线索切不出双字词），其余空白压成一个空格。 */
    public static String normalize(String raw) {
        if (raw == null) return "";
        return SPACES.matcher(HAN_BREAK.matcher(raw).replaceAll("")).replaceAll(" ").strip();
    }
    public static int visibleChars(String text) {
        return (int) text.codePoints().filter(c -> !Character.isWhitespace(c)).count();
    }
}
