package com.li.lipicturecloud.controller;

import com.li.lipicturecloud.infrastructure.document.DocumentFormat;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class DocumentControllerTest {
    @Test void onlyPdfIsShownInlineOthersAreDownloaded() {
        assertThat(DocumentController.contentDisposition(DocumentFormat.PDF, "开题 报告.pdf"))
                .isEqualTo("inline; filename*=UTF-8''%E5%BC%80%E9%A2%98%20%E6%8A%A5%E5%91%8A.pdf");
        assertThat(DocumentController.contentDisposition(DocumentFormat.DOCX, "a.docx")).isEqualTo("attachment; filename*=UTF-8''a.docx");
        assertThat(DocumentController.contentDisposition(DocumentFormat.TXT, "a.txt")).startsWith("attachment;");
        assertThat(DocumentController.contentDisposition(DocumentFormat.MD, "a.md")).startsWith("attachment;");
    }
}
