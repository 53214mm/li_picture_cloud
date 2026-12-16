package com.li.lipicturecloud.infrastructure.document;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PdfTextTest {
    @Test void joinsChineseAcrossLineBreaksAndCollapsesSpaces() {
        assertThat(PdfText.normalize("紫藤折\r\n纸调度法 is\n  here\t\n")).isEqualTo("紫藤折纸调度法 is here");
    }
    @Test void countsVisibleCodePoints() {
        assertThat(PdfText.visibleChars(" a\n紫 \t𠀀 ")).isEqualTo(3);
    }
}
