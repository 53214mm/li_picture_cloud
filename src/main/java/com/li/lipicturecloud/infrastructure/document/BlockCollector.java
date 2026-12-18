package com.li.lipicturecloud.infrastructure.document;

import com.li.lipicturecloud.infrastructure.document.TextDocumentReader.InvalidTextDocumentException;
import java.util.ArrayList;
import java.util.List;

/** 统一清洗、编号、计数。块内连续换行合并成一个，"\n\n" 留给切段时拼接用（需求038 侦查 §3）。
 *  超长段落切成相邻块：优先在末尾 200 字内的句末标点后或空白附近切，找不到才硬切；后续块标 joined（D-17）。 */
final class BlockCollector {
    private static final String SOFT_BREAKS = "\n。！？；…!?;";
    private final int maxChars;
    private final int maxBlockChars;
    private final List<TextBlock> blocks = new ArrayList<>();
    private int chars;

    BlockCollector(int maxChars, int maxBlockChars) {
        if (maxBlockChars < 2) throw new IllegalArgumentException("maxBlockChars");
        this.maxChars = maxChars;
        this.maxBlockChars = maxBlockChars;
    }

    List<TextBlock> blocks() { return blocks; }

    /** 解析器累积一段原文时随时调用：已收字数加上未收缓冲超过上限两倍即拒绝，不等整段读完（D-05）。
     *  用两倍是因为缓冲里还有将被清洗掉的控制字符和代理对，精确计数仍在 count() 里做。 */
    void checkPending(int pendingLength) {
        if ((long) chars + pendingLength > 2L * maxChars) throw new InvalidTextDocumentException("TOO_MANY_CHARS");
    }

    void heading(int level, String raw) {
        String text = normalize(raw).replace('\n', ' ').strip();
        if (text.isEmpty()) return;
        count(text);
        blocks.add(new TextBlock(blocks.size() + 1, "h", Math.max(1, Math.min(6, level)), text));
    }

    void paragraph(String raw) { add("p", raw); }

    void code(String raw) { add("code", raw); }

    private void add(String type, String raw) {
        String text = normalize(raw);
        if (text.isEmpty()) return;
        count(text);
        int start = 0;
        boolean joined = false;
        while (start < text.length()) {
            int limit = start;
            for (int n = 0; n < maxBlockChars && limit < text.length(); n++) {
                limit += Character.charCount(text.codePointAt(limit));
            }
            int end = limit == text.length() ? limit : cutPoint(text, start, limit);
            blocks.add(new TextBlock(blocks.size() + 1, type, 0, text.substring(start, end), joined));
            start = end;
            // 极端情形（连续单字行）没有可用的行内切点，按真实换行分段，避免拼成虚假短语。
            joined = start == text.length() || text.charAt(start) != '\n';
            if (!joined) start++;
        }
    }

    private int cutPoint(String text, int start, int limit) {
        int window = Math.min(200, maxBlockChars / 4);
        int floor = text.offsetByCodePoints(limit, -window);
        int cut = limit;
        for (int i = limit - 1; i >= floor; i--) {
            char c = text.charAt(i);
            if (SOFT_BREAKS.indexOf(c) >= 0 || Character.isWhitespace(c)) {
                cut = i + 1;
                break;
            }
        }
        // Understanding 会 strip 前导和正文。保留空白在续块内，保证前导长度和 UTF-16 位置一致。
        while (cut > start) {
            if (!Character.isWhitespace(text.charAt(cut - 1)) && text.charAt(cut) != '\n') return cut;
            cut = text.offsetByCodePoints(cut, -1);
        }
        return text.charAt(limit - 1) == '\n' ? limit - 1 : limit;
    }

    private void count(String text) {
        chars += text.codePointCount(0, text.length());
        if (chars > maxChars) throw new InvalidTextDocumentException("TOO_MANY_CHARS");
    }

    static String normalize(String raw) {
        var out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\n' || c == '\u2028' || c == '\u2029') {
                int end = out.length();
                while (end > 0 && " \t　".indexOf(out.charAt(end - 1)) >= 0) end--;
                out.setLength(end);
                if (end > 0 && out.charAt(end - 1) != '\n') out.append('\n');
            } else if (c == '\t' || !Character.isISOControl(c)) out.append(c);
        }
        return out.toString().strip();
    }
}
