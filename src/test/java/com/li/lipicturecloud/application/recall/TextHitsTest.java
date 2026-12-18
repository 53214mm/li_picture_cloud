package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.infrastructure.document.DocumentFormat;
import com.li.lipicturecloud.infrastructure.document.TextBlock;
import com.li.lipicturecloud.infrastructure.document.TextDocumentReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

class TextHitsTest {
    @TempDir Path dir;
    static TextBlock h(int no, String t) { return new TextBlock(no, "h", 1, t); }
    static TextBlock p(int no, String t) { return new TextBlock(no, "p", 0, t); }

    /** 按切段结果造召回段，召回顺序即段顺序。 */
    static List<TextHits.Segment> segments(List<TextBlock> blocks) {
        var drafts = TextChunks.drafts(blocks);
        List<TextHits.Segment> out = new ArrayList<>();
        for (int i = 0; i < drafts.size(); i++) out.add(new TextHits.Segment(100 + i, drafts.get(i).pageNo(), drafts.get(i).understanding()));
        return out;
    }
    static TextHits.Selection select(List<TextBlock> blocks, String query) {
        return TextHits.select(segments(blocks), query, RecallTerms.of(query));
    }

    @Test void twoBlocksInOneSegmentAreSeparateHits() {
        var s = select(List.of(h(1, "观测"), p(2, "甲组 海盐标尺"), p(3, "乙组 海盐标尺")), "海盐标尺");
        assertThat(segments(List.of(h(1, "观测"), p(2, "甲组 海盐标尺"), p(3, "乙组 海盐标尺")))).hasSize(1);
        assertThat(s.shown()).extracting(TextHits.Hit::blockNo, TextHits.Hit::offset, TextHits.Hit::length, TextHits.Hit::exact)
                .containsExactly(tuple(2, 3, 4, true), tuple(3, 3, 4, true));
        assertThat(s.shown().get(0).evidence()).contains("甲组");
        assertThat(s.shown().get(1).evidence()).contains("乙组");
        assertThat(s.more()).isZero();
    }

    @Test void wholePhraseBeatsScatteredWords() {
        var s = select(List.of(p(1, "青松 松七 七号 号校 校准"), p(2, "现场完成青松七号校准")), "青松七号校准");
        assertThat(s.shown()).singleElement().satisfies(hit -> {
            assertThat(hit.blockNo()).isEqualTo(2);
            assertThat(hit.offset()).isEqualTo("现场完成".length());
            assertThat(hit.length()).isEqualTo(6);
            assertThat(hit.evidence()).contains("青松七号校准");
        });
    }

    @Test void repeatedWordsEarlierInTheSameBlockDoNotMoveTheOffset() {
        String block = "青松 七号 校准，先记一笔。" + "无关内容。".repeat(110) + "下午完成青松七号校准。";
        var hit = select(List.of(p(1, block)), "青松七号校准").shown().getFirst();
        assertThat(hit.offset()).isEqualTo(block.indexOf("青松七号校准"));
        assertThat(hit.evidence()).contains("青松七号校准").doesNotContain("先记一笔");
    }

    @Test void naturalSentenceQueryStillFindsTheLiteralPart() {
        var hit = select(List.of(p(1, "上午检查。"), p(2, "完成青松七号校准后读数稳定。")), "我记得写过青松七号校准的记录").shown().getFirst();
        assertThat(hit.blockNo()).isEqualTo(2);
        assertThat(hit.exact()).isTrue();
        assertThat(hit.length()).isEqualTo("青松七号校准".length());
    }

    @Test void phraseAcrossAHardCutIsFoundOnceAndMappedBackToThePreviousBlock() throws Exception {
        Path file = Files.writeString(dir.resolve("a.txt"), "山".repeat(1797) + "青松七号校准后读数稳定", StandardCharsets.UTF_8);
        var blocks = new TextDocumentReader(TextDocumentReader.Limits.defaults()).read(file, DocumentFormat.TXT).blocks();
        assertThat(blocks).extracting(TextBlock::text).noneMatch(t -> t.contains("青松七号校准"));     // 单块里都没有完整短语
        var s = select(blocks, "青松七号校准");
        assertThat(s.shown()).singleElement().satisfies(hit -> {
            assertThat(hit.blockNo()).isEqualTo(2);
            assertThat(hit.offset()).isEqualTo(-"青松七".length());                  // 从第 1 块末尾 3 个字开始
            assertThat(hit.length()).isEqualTo(6);
            assertThat(hit.evidence()).contains("青松七号校准");
        });
    }

    @Test void phraseWhollyInsideTheLeadIsNotCountedTwice() {
        String first = "山".repeat(1700) + "青松七号校准" + "山".repeat(20);
        var s = select(List.of(p(1, first), new TextBlock(2, "p", 0, "后续部分", true)), "青松七号校准");
        assertThat(s.shown()).singleElement().satisfies(hit -> {
            assertThat(hit.blockNo()).isEqualTo(1);
            assertThat(hit.offset()).isEqualTo(1700);
        });
    }

    @Test void withoutLiteralTextItFallsBackToRelatedBlocksWithoutOffsets() {
        var s = select(List.of(p(1, "开头。"), p(2, "海边 标尺 读数")), "海盐标尺");
        assertThat(s.shown()).singleElement().satisfies(hit -> {
            assertThat(hit.exact()).isFalse();
            assertThat(hit.offset()).isZero();
            assertThat(hit.length()).isZero();
            assertThat(hit.blockNo()).isEqualTo(2);
        });
    }

    @Test void moreCountsPositionsNotSegments() {
        var blocks = new ArrayList<TextBlock>();
        for (int i = 0; i < 7; i++) { blocks.add(h(2 * i + 1, "第" + i + "节")); blocks.add(p(2 * i + 2, "这里写到海盐标尺。")); }
        var s = select(blocks, "海盐标尺");
        assertThat(s.shown()).extracting(TextHits.Hit::blockNo).containsExactly(2, 4, 6, 8, 10);
        assertThat(s.more()).isEqualTo(2);

        var same = List.of(p(1, "甲 海盐标尺"), p(2, "乙 海盐标尺"), p(3, "丙 海盐标尺"), p(4, "丁 海盐标尺"), p(5, "戊 海盐标尺"), p(6, "己 海盐标尺"));
        var inOne = select(same, "海盐标尺");                                       // 同一个段里 6 处
        assertThat(inOne.shown()).hasSize(5);
        assertThat(inOne.more()).isEqualTo(1);
    }

    @Test void unscannedCandidateSegmentsAreExcluded() {
        var blocks = new ArrayList<TextBlock>();
        for (int i = 0; i < 25; i++) { blocks.add(h(2 * i + 1, "第" + i + "节")); blocks.add(p(2 * i + 2, "这里写到海盐标尺。")); }
        var s = select(blocks, "海盐标尺");
        assertThat(s.shown()).hasSize(5);
        assertThat(s.more()).isEqualTo(20 - 5);
    }

    @Test void onlyCountVerifiedDistinctPositionsInTheFirstTwentySegments() {
        var blocks = new ArrayList<TextBlock>();
        for (int i = 0; i < 20; i++) {
            blocks.add(h(blocks.size() + 1, "节"));
            blocks.add(p(blocks.size() + 1, i < 6 ? "海盐标尺" : "无关"));
        }
        for (int extra : List.of(0, 1, 3)) {
            var copy = new ArrayList<>(blocks);
            copy.add(h(copy.size() + 1, "节"));
            copy.add(p(copy.size() + 1, "无关"));
            for (int i = 0; i < extra; i++) copy.add(p(copy.size() + 1, "海盐标尺"));
            var s = select(copy, "海盐标尺");
            assertThat(s.shown()).hasSize(5).allMatch(hit -> hit.exact() && hit.offset() == 0);
            assertThat(s.more()).isOne();
        }
        var candidates = segments(blocks);
        var repeated = new ArrayList<>(candidates.subList(0, 6));
        repeated.addAll(candidates);
        var related = TextHits.select(repeated, "不相干", RecallTerms.of("不相干"));
        assertThat(related.shown()).hasSize(5).allMatch(hit -> !hit.exact());
        assertThat(related.more()).isEqualTo(9); // 20 段里只有 14 个不同的块
    }

    @Test void realSoftCutsKeepOffsetsAndDoNotCreateAPhraseAcrossALineBreak() throws Exception {
        for (String gap : List.of(" ", "\n", "\t")) {
            String body = "山".repeat(1797) + "青松" + gap + "七号校准";
            Path file = Files.writeString(dir.resolve("a.md"), body);
            var blocks = new TextDocumentReader(TextDocumentReader.Limits.defaults()).read(file, DocumentFormat.MD).blocks();
            var hit = select(blocks, "青松七号校准").shown().getFirst();
            assertThat(hit.length()).isEqualTo(4);
            assertThat(blocks.get(hit.blockNo() - 1).text().startsWith("七号校准", hit.offset())).isTrue();
        }
    }

    @Test void overlappingOccurrencesAcrossACutAreCountedOnce() {
        var s = select(List.of(p(1, "山".repeat(1795) + "青松七号校"), new TextBlock(2, "p", 0, "准完成", true)), "青松七号校准");
        assertThat(s.shown()).singleElement().satisfies(h -> {
            assertThat(h.offset()).isEqualTo(-5);
            assertThat(h.length()).isEqualTo(6);
        });
    }

    @Test void fullLongPhraseOutranksFiveShorterPrefixes() {
        String query = "山".repeat(64) + "河".repeat(26);
        var blocks = new ArrayList<TextBlock>();
        for (int i = 1; i <= 5; i++) blocks.add(p(i, query.substring(0, 64)));
        blocks.add(p(6, query));
        var result = select(blocks, query);
        assertThat(result.shown()).extracting(TextHits.Hit::blockNo, TextHits.Hit::length)
                .containsExactly(tuple(6, 90));
        assertThat(result.more()).isZero();
    }

    @Test void matchThresholdCountsLettersAndOffsetsCountUtf16Units() {
        var result = select(List.of(p(1, "𠀀𠀁𠀂"), p(2, "😀𠀀𠀁𠀂山")), "𠀀𠀁𠀂山");
        assertThat(result.shown()).extracting(TextHits.Hit::blockNo, TextHits.Hit::offset, TextHits.Hit::length)
                .containsExactly(tuple(2, 2, 7));
    }

    @Test void englishMatchesIgnoreCase() {
        var hit = select(List.of(p(1, "abc"), p(2, "Hello World")), "world").shown().getFirst();
        assertThat(hit.blockNo()).isEqualTo(2);
        assertThat(hit.offset()).isEqualTo(6);
    }

    @Test void queryRunsSplitOnPunctuationAndSpaces() {
        assertThat(TextHits.runs("海盐标尺，甲组 a")).containsExactly("海盐标尺", "甲组");
        assertThat(TextHits.runs("")).isEmpty();
    }
}
