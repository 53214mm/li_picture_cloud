package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.infrastructure.document.TextBlock;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class TextChunksTest {
    static TextBlock h(int no, String t) { return new TextBlock(no, "h", 1, t); }
    static TextBlock p(int no, String t) { return new TextBlock(no, "p", 0, t); }
    static TextBlock joined(int no, String t) { return new TextBlock(no, "p", 0, t, true); }
    static int chars(String s) { return s.codePointCount(0, s.length()); }

    @Test void chunksNeverCrossHeadingsAndStartAtFirstBlock() {
        var drafts = TextChunks.drafts(List.of(p(1, "前言"), h(2, "现场记录"), p(3, "甲"), p(4, "乙"), h(5, "空标题"), h(6, "结论"), p(7, "丙")));
        assertThat(drafts).extracting(d -> d.pageNo(), d -> d.understanding().summary(), d -> d.understanding().text())
                .containsExactly(tuple(1, "", "前言"), tuple(3, "现场记录", "甲\n\n乙"), tuple(7, "结论", "丙"));
        assertThat(drafts).allSatisfy(d -> {
            assertThat(d.model()).isEqualTo(TextChunks.MODEL);
            assertThat(d.promptVersion()).isEqualTo(TextChunks.PROMPT_VERSION);
            assertThat(d.understanding().app()).isEmpty();
            assertThat(d.understanding().visual()).isEmpty();
            assertThat(d.understanding().keywords()).isEmpty();
        });
    }

    @Test void separatorsCountTowardsTheLimitAndOversizedBlockStaysWhole() {
        var blocks = new ArrayList<TextBlock>();
        blocks.add(h(1, "标题"));
        blocks.add(p(2, "字".repeat(499)));
        blocks.add(p(3, "字".repeat(499)));          // 499+2+499 = 1000，正好并入
        blocks.add(p(4, "字"));                      // 再加 2+1 超过 1000，另起一段
        blocks.add(p(5, "字".repeat(1500)));         // 单块超过 1000 也独占一段
        assertThat(TextChunks.drafts(blocks)).extracting(d -> d.pageNo()).containsExactly(2, 4, 5);
    }

    @Test void thousandShortLinesStayInsideTheTextVector() {
        var blocks = new ArrayList<TextBlock>();
        for (int i = 1; i <= 1000; i++) blocks.add(p(i, "字"));
        blocks.add(p(1001, "末行标记"));
        var drafts = TextChunks.drafts(blocks);
        assertThat(drafts).allSatisfy(d -> assertThat(chars(d.understanding().text())).isLessThanOrEqualTo(TextChunks.MAX_CHUNK_CHARS));
        var last = drafts.getLast().understanding();
        assertThat(RecallDocuments.textForVector(last)).endsWith("末行标记");
        assertThat(drafts.stream().mapToInt(d -> d.understanding().text().split("\n\n").length).sum()).isEqualTo(1001);
    }

    @Test void joinedBlockStartsANewChunkWithTheTailOfThePreviousBlockAsLead() {
        String first = "山".repeat(1797) + "青松七";
        var drafts = TextChunks.drafts(List.of(h(1, "记录"), p(2, first), joined(3, "号校准后读数稳定"), p(4, "下一段")));
        assertThat(drafts).extracting(d -> d.pageNo()).containsExactly(2, 3);
        var second = drafts.get(1).understanding();
        assertThat(second.visual()).hasSize(TextChunks.LEAD_CHARS).isEqualTo(first.substring(first.length() - TextChunks.LEAD_CHARS));
        assertThat(second.text()).startsWith(second.visual() + "号校准").contains("青松七号校准").endsWith("\n\n下一段");
        assertThat(second.summary()).isEqualTo("记录");
        assertThat(drafts).allSatisfy(d -> assertThat(chars(d.understanding().text())).isLessThanOrEqualTo(TextChunks.MAX_STORED_CHARS));
    }

    @Test void longHeadingsAreCut() {
        var drafts = TextChunks.drafts(List.of(h(1, "题".repeat(300)), p(2, "正文")));
        assertThat(drafts.getFirst().understanding().summary()).hasSize(TextChunks.MAX_HEADING_CHARS);
    }

    @Test void headingOnlyDocumentsHaveNoSections() {
        assertThat(TextChunks.drafts(List.of(h(1, "只有标题")))).isEmpty();
    }

    @Test void moreThan600NaturalParagraphsCanStillFitIn600Sections() {
        var blocks = new ArrayList<TextBlock>();
        for (int i = 1; i <= 1500; i++) blocks.add(p(i, "第" + i + "段"));
        assertThat(TextChunks.drafts(blocks).size()).isLessThan(TextChunks.MAX_SECTIONS);
        var exact = new ArrayList<TextBlock>();
        for (int i = 0; i < 601; i++) { exact.add(h(2 * i + 1, "节" + i)); exact.add(p(2 * i + 2, "正文")); }
        assertThat(TextChunks.drafts(exact.subList(0, 1200))).hasSize(600);
        assertThat(TextChunks.drafts(exact)).hasSize(601);
    }
}
