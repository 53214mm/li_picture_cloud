package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.AssetRepository.SegmentDraft;
import com.li.lipicturecloud.domain.recall.Understanding;
import com.li.lipicturecloud.infrastructure.document.TextBlock;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** 文本文档切段（需求038 D-03、D-17）。上传核对段数和后台整理共用这一份算法。
 *  段不跨标题；按块原文加分隔符 "\n\n" 累计，不超过 1000 字才并入，单块（≤1800 字）可独占一段。
 *  续块（TextBlock.joined）总是另起一段，开头接上一块末尾 60 字作前导，保证跨硬切边界的短语在一段里完整出现。
 *  存储：pageNo = 段首块号；summary = 所在标题（无则空串）；visual = 前导原文（无则空串，仅供定位换算）；
 *  text = 前导 + 各块原文以 "\n\n" 连接，总长不超过 2000 字，即正文向量输入的全部（RecallDocuments.textForVector）。 */
public final class TextChunks {
    public static final int MAX_CHUNK_CHARS = 1000;
    public static final int MAX_STORED_CHARS = 2000;
    public static final int LEAD_CHARS = 60;
    public static final int MAX_SECTIONS = 600;
    public static final int MAX_HEADING_CHARS = 200;
    public static final String SEPARATOR = "\n\n";
    public static final String MODEL = "doc-text";
    public static final String PROMPT_VERSION = "doc-blocks-v1";

    private TextChunks() { }

    public static List<SegmentDraft> drafts(List<TextBlock> blocks) {
        List<SegmentDraft> out = new ArrayList<>();
        List<TextBlock> current = new ArrayList<>();
        String heading = "", lead = "";
        TextBlock previous = null;
        int size = 0;
        for (TextBlock block : blocks) {
            if (block.heading()) {
                flush(out, current, heading, lead);
                size = 0;
                heading = cut(block.text());
                previous = null;
                continue;
            }
            int length = chars(block.text());
            if (!current.isEmpty() && (block.joined() || size + chars(SEPARATOR) + length > MAX_CHUNK_CHARS)) {
                flush(out, current, heading, lead);
                size = 0;
            }
            if (current.isEmpty()) {
                lead = block.joined() && previous != null ? tail(previous.text()) : "";
                size = chars(lead) + length;
            } else {
                size += chars(SEPARATOR) + length;
            }
            current.add(block);
            previous = block;
        }
        flush(out, current, heading, lead);
        return out;
    }

    private static void flush(List<SegmentDraft> out, List<TextBlock> current, String heading, String lead) {
        if (current.isEmpty()) return;
        String text = lead + current.stream().map(TextBlock::text).collect(Collectors.joining(SEPARATOR));
        if (chars(text) > MAX_STORED_CHARS) throw new IllegalStateException("text chunk too long");   // 单块上限配置错时立刻暴露
        out.add(new SegmentDraft(current.getFirst().no(), new Understanding(text, "", lead, heading, List.of()), MODEL, PROMPT_VERSION));
        current.clear();
    }

    private static int chars(String text) { return text.codePointCount(0, text.length()); }

    private static String tail(String text) {
        int n = chars(text);
        return n <= LEAD_CHARS ? text : text.substring(text.offsetByCodePoints(0, n - LEAD_CHARS));
    }

    private static String cut(String text) {
        return chars(text) <= MAX_HEADING_CHARS ? text : text.substring(0, text.offsetByCodePoints(0, MAX_HEADING_CHARS));
    }
}
