package com.li.lipicturecloud.application.device;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OcrTextTest {
    @Test void fullWidthBecomesHalfWidth() {
        assertEquals("16:00~17:00", OcrText.normalize("16 ： 00 ～ 17 ： 00").replace(" ", ""));
    }

    @Test void joinsCjkSeparatedBySpaces() {
        assertEquals("命中缓存", OcrText.normalize("命 中　缓\t存"));
    }

    @Test void fixesDashBetweenAlnum() {
        assertEquals("bug-014", OcrText.normalize("bug 一 014"));
        assertEquals("A-B-C", OcrText.normalize("A — B － C"));
    }

    @Test void dropsSpaceBeforePunctuation() {
        assertEquals("a.b", OcrText.normalize("a .b"));
    }

    @Test void keepsLineBreaks() {
        assertEquals("第一行\n第二行", OcrText.normalize("第一行\n第二行"));
        assertEquals("a\n.b", OcrText.normalize("a\n.b"));
    }

    @Test void truncatesAtLimit() {
        assertEquals(20_000, OcrText.normalize("字".repeat(30_000)).length());
        String prefix = "字".repeat(19_999);
        assertEquals(prefix, OcrText.normalize(prefix + "🌅"));
    }

    @Test void nullIsEmpty() { assertEquals("", OcrText.normalize(null)); }
}
