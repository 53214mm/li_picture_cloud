package com.li.lipicturecloud.infrastructure.document;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.li.lipicturecloud.infrastructure.document.TestDocx.*;
import static org.assertj.core.api.Assertions.*;

class TextDocumentReaderTest {
    @TempDir Path dir;
    final TextDocumentReader reader = new TextDocumentReader(TextDocumentReader.Limits.defaults());

    TextDocument docx(String body) throws Exception {
        return reader.read(write(dir, "a.docx", bytes(body)), DocumentFormat.DOCX);
    }
    TextDocument text(String name, byte[] data, DocumentFormat format) throws Exception {
        return reader.read(write(dir, name, data), format);
    }
    static String code(Throwable e) { return ((TextDocumentReader.InvalidTextDocumentException) e).code(); }

    @Test void formatsAreChosenByExtensionOnly() {
        assertThat(DocumentFormat.ofFileName("报告.DOCX")).isEqualTo(DocumentFormat.DOCX);
        assertThat(DocumentFormat.ofFileName("笔记.md")).isEqualTo(DocumentFormat.MD);
        assertThat(DocumentFormat.ofFileName("a.txt")).isEqualTo(DocumentFormat.TXT);
        assertThat(DocumentFormat.ofFileName("a.pdf")).isEqualTo(DocumentFormat.PDF);
        for (String name : List.of("a.doc", "a.ppt", "a.pptx", "a.xlsx", "a.markdown", "docx", ""))
            assertThat(DocumentFormat.ofFileName(name)).as(name).isNull();
    }

    @Test void docxHeadingsParagraphsTablesAndBreaksKeepOrderAndNumbers() throws Exception {
        var doc = docx(h("Heading1", "现场记录")
                + p("第一段")
                + "<w:p><w:pPr><w:tabs><w:tab w:val=\"left\" w:pos=\"720\"/></w:tabs></w:pPr>"
                + "<w:r><w:t>第二行</w:t><w:br/><w:t>换行后</w:t><w:tab/><w:t>制表</w:t></w:r></w:p>"
                + "<w:p></w:p>"                                                   // 空段不算块
                + "<w:tbl><w:tr><w:tc>" + p("表格里的字") + "</w:tc></w:tr></w:tbl>"
                + h("2", "结论")
                + "<w:p><w:r><mc:AlternateContent><mc:Choice><w:drawing><w:txbxContent>" + p("文本框") + "</w:txbxContent></w:drawing></mc:Choice>"
                + "<mc:Fallback>" + p("兼容副本") + "</mc:Fallback></mc:AlternateContent><w:t>正文</w:t></w:r></w:p>"
                + "<w:p><w:pPr><w:outlineLvl w:val=\"0\"/></w:pPr><w:r><w:t>大纲级别标题</w:t></w:r></w:p>");
        assertThat(doc.format()).isEqualTo(DocumentFormat.DOCX);
        assertThat(doc.blocks()).containsExactly(
                new TextBlock(1, "h", 1, "现场记录"),
                new TextBlock(2, "p", 0, "第一段"),
                new TextBlock(3, "p", 0, "第二行\n换行后\t制表"),
                new TextBlock(4, "p", 0, "表格里的字"),
                new TextBlock(5, "h", 2, "结论"),
                new TextBlock(6, "p", 0, "正文"),
                new TextBlock(7, "h", 1, "大纲级别标题"));
    }

    @Test void docxProblemsHaveDistinctCodes() throws Exception {
        byte[] ole2 = new byte[512];
        System.arraycopy(new byte[]{(byte)0xD0,(byte)0xCF,0x11,(byte)0xE0,(byte)0xA1,(byte)0xB1,0x1A,(byte)0xE1}, 0, ole2, 0, 8);
        assertThatThrownBy(() -> text("old.docx", ole2, DocumentFormat.DOCX)).satisfies(e -> assertThat(code(e)).isEqualTo("LEGACY_OR_ENCRYPTED"));
        assertThatThrownBy(() -> text("fake.docx", "纯文本".getBytes(StandardCharsets.UTF_8), DocumentFormat.DOCX))
                .satisfies(e -> assertThat(code(e)).isEqualTo("NOT_DOCX"));
        assertThatThrownBy(() -> docx("<w:p><w:r><w:t>未闭合")).satisfies(e -> assertThat(code(e)).isEqualTo("NOT_DOCX"));
        assertThatThrownBy(() -> docx(p(" ") + "<w:p/>")).satisfies(e -> assertThat(code(e)).isEqualTo("NO_TEXT"));
    }

    @Test void docxDoesNotResolveExternalEntities() throws Exception {
        Path secret = Files.writeString(dir.resolve("secret.txt"), "绝密内容");
        String body = "<!DOCTYPE w:document [<!ENTITY x SYSTEM \"" + secret.toUri() + "\">]>"
                + "<w:document xmlns:w=\"" + W + "\"><w:body>" + p("&x;") + "</w:body></w:document>";
        Path file = dir.resolve("xxe.docx");
        try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new java.util.zip.ZipEntry("word/document.xml"));
            zip.write(body.getBytes(StandardCharsets.UTF_8));
        }
        // JDK 的 StAX 关掉 DTD 后通常直接报「实体未声明」；无论报错还是忽略，都不能把外部文件读进正文
        try {
            assertThat(reader.read(file, DocumentFormat.DOCX).blocks()).noneMatch(b -> b.text().contains("绝密"));
        } catch (TextDocumentReader.InvalidTextDocumentException e) {
            assertThat(e.code()).isIn("NOT_DOCX", "NO_TEXT");
        }
    }

    @Test void docxXmlLargerThanLimitStopsEarly() throws Exception {
        var small = new TextDocumentReader(new TextDocumentReader.Limits(20L << 20, 200_000, 2000, 4096));
        Path file = write(dir, "big.docx", bytes(p("字".repeat(5000))));
        assertThatThrownBy(() -> small.read(file, DocumentFormat.DOCX)).satisfies(e -> assertThat(code(e)).isEqualTo("TOO_LARGE"));
    }

    @Test void txtDetectsUtf8BomAndGbkAndKeepsEachNonBlankLine() throws Exception {
        String body = "第一行\r\n\r\n  第二行  \n第三行";
        for (byte[] data : List.of(body.getBytes(StandardCharsets.UTF_8),
                ("\uFEFF" + body).getBytes(StandardCharsets.UTF_8), body.getBytes(Charset.forName("GBK")))) {
            assertThat(text("a.txt", data, DocumentFormat.TXT).blocks()).extracting(TextBlock::text)
                    .containsExactly("第一行", "第二行", "第三行");
        }
    }

    @Test void txtRejectsUtf16UnknownBytesAndEmptyFiles() throws Exception {
        byte[] utf16 = ("\uFEFF这是 UTF-16").getBytes(StandardCharsets.UTF_16LE);
        assertThatThrownBy(() -> text("a.txt", utf16, DocumentFormat.TXT)).satisfies(e -> assertThat(code(e)).isEqualTo("UNSUPPORTED_ENCODING"));
        byte[] bad = {(byte)0x81, 0x20, (byte)0xFF, (byte)0xFE, (byte)0x80, 0x7F};
        assertThatThrownBy(() -> text("b.txt", bad, DocumentFormat.TXT)).satisfies(e -> assertThat(code(e)).isEqualTo("UNKNOWN_ENCODING"));
        byte[] latin1 = "Café crème brûlée".repeat(20).getBytes(StandardCharsets.ISO_8859_1);
        assertThatThrownBy(() -> text("c.txt", latin1, DocumentFormat.TXT)).satisfies(e -> assertThat(code(e)).isEqualTo("UNKNOWN_ENCODING"));
        assertThatThrownBy(() -> text("d.txt", " \n\n\t\n".getBytes(StandardCharsets.UTF_8), DocumentFormat.TXT))
                .satisfies(e -> assertThat(code(e)).isEqualTo("NO_TEXT"));
    }

    @Test void markdownHeadingsCodeListsAndHtmlStayAsText() throws Exception {
        String md = """
                # 读书笔记
                第一段第一行
                第一段第二行

                ## 渡口观察 ##
                - 列表一
                - 列表二
                ---
                ```
                code 1

                code 2
                ```
                <script>alert(1)</script>
                ~~~
                未闭合的代码""";
        assertThat(text("n.md", md.getBytes(StandardCharsets.UTF_8), DocumentFormat.MD).blocks()).containsExactly(
                new TextBlock(1, "h", 1, "读书笔记"),
                new TextBlock(2, "p", 0, "第一段第一行\n第一段第二行"),
                new TextBlock(3, "h", 2, "渡口观察"),
                new TextBlock(4, "p", 0, "- 列表一"),
                new TextBlock(5, "p", 0, "- 列表二"),
                new TextBlock(6, "code", 0, "code 1\ncode 2"),
                new TextBlock(7, "p", 0, "<script>alert(1)</script>"),
                new TextBlock(8, "code", 0, "未闭合的代码"));
    }

    @Test void longBlocksAreSplitAndBlocksNeverContainBlankLinesOrEdgeNewlines() throws Exception {
        var limited = new TextDocumentReader(new TextDocumentReader.Limits(20L << 20, 200_000, 10, 64L << 20));
        var doc = limited.read(write(dir, "l.txt", "一二三四五六七八九十甲乙丙".getBytes(StandardCharsets.UTF_8)), DocumentFormat.TXT);
        assertThat(doc.blocks()).extracting(TextBlock::no, TextBlock::text, TextBlock::joined)      // 没有标点可切：硬切
                .containsExactly(tuple(1, "一二三四五六七八九十", false), tuple(2, "甲乙丙", true));
        var soft = limited.read(write(dir, "s.txt", "一二三四五六七八。九十甲乙丙\n下一段".getBytes(StandardCharsets.UTF_8)), DocumentFormat.TXT);
        assertThat(soft.blocks()).extracting(TextBlock::no, TextBlock::text, TextBlock::joined)     // 末尾窗口内有句号：在句号后切
                .containsExactly(tuple(1, "一二三四五六七八。", false), tuple(2, "九十甲乙丙", true), tuple(3, "下一段", false));
        var md = reader.read(write(dir, "m.md", "```\n\n\na\n\n\nb\n\n```".getBytes(StandardCharsets.UTF_8)), DocumentFormat.MD);
        assertThat(md.blocks()).allSatisfy(b -> {
            assertThat(b.text()).doesNotContain("\n\n");
            assertThat(b.text()).doesNotStartWith("\n").doesNotEndWith("\n");
        });
    }

    @Test void docxLongParagraphIsRejectedWhileStillReadingIt() throws Exception {
        // 上限 50 字：缓冲超过 100 字就该拒绝。段落没闭合、后面还是坏 XML，若等到段尾才检查就会报 NOT_DOCX
        var limited = new TextDocumentReader(new TextDocumentReader.Limits(20L << 20, 50, 2000, 64L << 20));
        String runs = ("<w:r><w:t>" + "字".repeat(30) + "</w:t></w:r>").repeat(5);
        Path file = write(dir, "long.docx", bytes("<w:p>" + runs + "<w:r><w:t>未闭合<<<"));
        assertThatThrownBy(() -> limited.read(file, DocumentFormat.DOCX)).satisfies(e -> assertThat(code(e)).isEqualTo("TOO_MANY_CHARS"));
    }

    @Test void utf8BomWithInvalidBytesIsNotGuessedAsGbk() throws Exception {
        byte[] gbk = "竹简驿站迁址".getBytes(Charset.forName("GBK"));
        byte[] data = new byte[gbk.length + 3];
        data[0] = (byte) 0xEF; data[1] = (byte) 0xBB; data[2] = (byte) 0xBF;
        System.arraycopy(gbk, 0, data, 3, gbk.length);
        assertThatThrownBy(() -> text("bom.txt", data, DocumentFormat.TXT)).satisfies(e -> assertThat(code(e)).isEqualTo("UNKNOWN_ENCODING"));
        assertThatThrownBy(() -> text("bom.md", data, DocumentFormat.MD)).satisfies(e -> assertThat(code(e)).isEqualTo("UNKNOWN_ENCODING"));
    }

    @Test void nulAnywhereInTheFileIsRejected() throws Exception {
        byte[] late = ("正文".repeat(6000) + "\u0000尾").getBytes(StandardCharsets.UTF_8);       // NUL 在第 36000 字节附近
        assertThatThrownBy(() -> text("late.txt", late, DocumentFormat.TXT)).satisfies(e -> assertThat(code(e)).isEqualTo("UNSUPPORTED_ENCODING"));
        byte[] gbkLate = ("正文".repeat(6000) + "\u0000尾").getBytes(Charset.forName("GBK"));
        assertThatThrownBy(() -> text("late.md", gbkLate, DocumentFormat.MD)).satisfies(e -> assertThat(code(e)).isEqualTo("UNSUPPORTED_ENCODING"));
    }

    @Test void tooManyCharactersIsRejectedForEveryFormat() throws Exception {
        var limited = new TextDocumentReader(new TextDocumentReader.Limits(20L << 20, 50, 2000, 64L << 20));
        byte[] longText = "字".repeat(60).getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> limited.read(write(dir, "a.txt", longText), DocumentFormat.TXT))
                .satisfies(e -> assertThat(code(e)).isEqualTo("TOO_MANY_CHARS"));
        assertThatThrownBy(() -> limited.read(write(dir, "a.docx", bytes(p("字".repeat(30)) + p("字".repeat(30)))), DocumentFormat.DOCX))
                .satisfies(e -> assertThat(code(e)).isEqualTo("TOO_MANY_CHARS"));
    }

    @Test void longMarkdownSeparatorsAndFenceLikeCodeDoNotLoseContent() throws Exception {
        String md = "-".repeat(12000) + "\n~~~\n~~~text\nend\n~~~";
        var blocks = text("a.md", md.getBytes(StandardCharsets.UTF_8), DocumentFormat.MD).blocks();
        assertThat(blocks).containsExactly(new TextBlock(1, "code", 0, "~~~text\nend"));
    }

    @Test void unicodeCountsCodePointsAndKeepsSurrogatePairs() throws Exception {
        String body = "字".repeat(1799) + "😀".repeat(198201);
        var blocks = text("a.txt", body.getBytes(StandardCharsets.UTF_8), DocumentFormat.TXT).blocks();
        assertThat(blocks.getFirst().text()).endsWith("😀");
        assertThat(blocks.stream().map(TextBlock::text).collect(java.util.stream.Collectors.joining()).equals(body)).isTrue();
        assertThatThrownBy(() -> text("a.txt", (body + "字").getBytes(StandardCharsets.UTF_8), DocumentFormat.TXT))
                .satisfies(e -> assertThat(code(e)).isEqualTo("TOO_MANY_CHARS"));
    }

    @Test void trailingNewlineDoesNotCountAgainstSupplementaryCharacterLimit() throws Exception {
        var data = ("😀".repeat(200_000) + "\r\n").getBytes(StandardCharsets.UTF_8);
        assertThat(text("a.txt", data, DocumentFormat.TXT).blocks()).hasSize(112);
    }

    @Test void softBreakPreservesInternalWhitespaceForSearchAndReading() throws Exception {
        for (String gap : List.of(" ", "\n", "\t")) {
            String line = "山".repeat(1799) + gap + "后续内容";
            var blocks = text("a.md", line.getBytes(StandardCharsets.UTF_8), DocumentFormat.MD).blocks();
            assertThat(blocks).hasSize(2);
            assertThat(blocks.getLast().joined()).isTrue();
            assertThat(blocks.getFirst().text().stripTrailing()).isEqualTo(blocks.getFirst().text());
            assertThat(blocks.getFirst().text() + blocks.getLast().text()).isEqualTo(line);
        }
    }

    @Test void controlCharactersAreDroppedButTabsAndNewlinesKept() throws Exception {
        var doc = text("c.txt", "前\u0001后\t尾".getBytes(StandardCharsets.UTF_8), DocumentFormat.TXT);
        assertThat(doc.blocks()).extracting(TextBlock::text).containsExactly("前后\t尾");
    }
}
