package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.Understanding;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class PdfPageDocumentsTest {
    @Test void describesTextAndScannedPages() {
        var u = new Understanding("甲".repeat(600),"","","",List.of());
        assertThat(PdfPageDocuments.describe("开题报告.pdf",3,u)).isEqualTo("PDF 文档《开题报告.pdf》第 3 页\n"+"甲".repeat(500));
        var scan = new Understanding("字","","图","扫描图",List.of());
        assertThat(PdfPageDocuments.describe("a.pdf",1,scan)).endsWith(RecallDocuments.describe(scan));
    }
}
