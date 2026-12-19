package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.Understanding;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 文本文档的命中位置（需求038 D-08）。仍由检索段召回，这里只在召回到的段里找原文位置；块号、偏移、摘录都取自原文，不经模型。
 *  精确命中：块里出现查询原文的一段连续文字（取最长的一处，同长取靠前），长度 ≥ min(4, 查询最长连续词) 且不短于全文档最佳的 80%。
 *  没有精确命中时退为「相关段落」：每个召回段给一个词窗口得分最高的块，不给偏移、不高亮。查询原文只在内存里用，不进 URL 和日志。 */
public final class TextHits {
    public static final int MAX_SHOWN = 5;
    public static final int MAX_SCANNED_SEGMENTS = 20;

    /** 召回到的一个检索段：firstBlockNo 即 asset_segment.pageNo。 */
    public record Segment(long id, int firstBlockNo, Understanding understanding) { }

    /** offset、length 为 UTF-16 下标与长度，相对 blockNo 块开头；offset 为负表示短语从上一块末尾开始（跨硬切边界，D-17）。
     *  exact 为 false 时是相关段落，offset、length 都是 0。 */
    public record Hit(long segmentId, int blockNo, int offset, int length, boolean exact, String heading, String evidence) { }

    /** more 只计已检查且未展示的定位结果，精确命中按处计，相关段落按段计。 */
    public record Selection(List<Hit> shown, int more) { }

    private record Part(Segment segment, int blockNo, String text, String lower, int base) { }
    private record Match(int index, int length, int chars) { }
    private record Found(int rank, Part part, Match match) { }

    private TextHits() { }

    /** segments：同一份文档召回到的段，按分数从高到低。 */
    public static Selection select(List<Segment> segments, String query, Set<String> terms) {
        List<int[]> runs = runs(query).stream().map(run -> run.codePoints().toArray()).toList();
        int minExact = Math.min(4, runs.stream().mapToInt(run -> run.length).max().orElse(0));
        int scanned = Math.min(segments.size(), MAX_SCANNED_SEGMENTS);
        List<Found> found = new ArrayList<>();
        if (minExact >= 2) for (int rank = 0; rank < scanned; rank++) {
            for (Part part : parts(segments.get(rank))) {
                Match m = longest(part.lower(), runs, part.base());
                if (m != null) found.add(new Found(rank, part, m));
            }
        }
        int best = found.stream().mapToInt(f -> f.match().chars()).max().orElse(0);
        List<Found> exact = found.stream()
                .filter(f -> f.match().chars() >= minExact && f.match().chars() * 5 >= best * 4)
                .sorted(Comparator.comparingInt((Found f) -> -f.match().chars()).thenComparingInt(Found::rank)
                        .thenComparingInt(f -> f.part().blockNo()))
                .toList();
        // D-22：两条路径均先核实前 20 段并按块去重，再计算未展示数。
        Map<Integer, Hit> byBlock = new LinkedHashMap<>();
        if (exact.isEmpty()) {
            for (int i = 0; i < scanned; i++) {
                Hit hit = related(segments.get(i), terms);
                byBlock.putIfAbsent(hit.blockNo(), hit);
            }
        } else {
            for (Found f : exact) byBlock.putIfAbsent(f.part().blockNo(), exactHit(f));
            // 跨块短语可能在前块末尾留下一个也达 80% 门槛的前缀，不能再算一处。
            for (Found f : exact) {
                Part part = f.part();
                Hit next = byBlock.get(part.blockNo() + 1);
                if (next == null || next.offset() >= 0) continue;
                int start = part.text().length() + next.offset();
                if (f.match().index() >= start && f.match().length() < next.length()) {
                    byBlock.remove(part.blockNo(), exactHit(f));
                }
            }
        }
        List<Hit> ranked = List.copyOf(byBlock.values());
        List<Hit> shown = ranked.stream().limit(MAX_SHOWN).sorted(Comparator.comparingInt(Hit::blockNo)).toList();
        return new Selection(shown, ranked.size() - shown.size());
    }

    /** 查询里由字母、数字（含汉字）连成的片段，至少 2 个字符，小写。 */
    static List<String> runs(String query) {
        Set<String> runs = new LinkedHashSet<>();
        String lower = query == null ? "" : query.toLowerCase(Locale.ROOT);
        var run = new StringBuilder();
        for (int i = 0; i <= lower.length(); ) {
            int c = i < lower.length() ? lower.codePointAt(i) : ' ';
            if (Character.isLetterOrDigit(c)) run.appendCodePoint(c);
            else {
                if (run.codePointCount(0, run.length()) >= 2) runs.add(run.toString());
                run.setLength(0);
            }
            i += i < lower.length() ? Character.charCount(c) : 1;
        }
        return List.copyOf(runs);
    }

    private static List<Part> parts(Segment segment) {
        Understanding u = segment.understanding();
        String text = u.text();
        String lead = u.visual() != null && !u.visual().isEmpty() && text.startsWith(u.visual()) ? u.visual() : "";
        List<Part> parts = new ArrayList<>();
        int start = 0, no = segment.firstBlockNo();
        while (true) {
            int end = text.indexOf(TextChunks.SEPARATOR, start);
            String piece = text.substring(start, end < 0 ? text.length() : end);
            String lower = piece.toLowerCase(Locale.ROOT);
            parts.add(new Part(segment, no++, piece, lower.length() == piece.length() ? lower : piece, start == 0 ? lead.length() : 0));
            if (end < 0) return parts;
            start = end + TextChunks.SEPARATOR.length();
        }
    }

    /** 块里最长的一段查询原文；只接受结束位置越过 minEnd 的出现（前导里完整出现的短语归上一段，不重复计）。 */
    private static Match longest(String text, List<int[]> runs, int minEnd) {
        // 最长公共子串。查询至多 200 字，按码点比较，返回给浏览器时换算成 UTF-16。
        Match best = null;
        for (int[] run : runs) {
            int[] lengths = new int[run.length + 1];
            for (int end = 0; end < text.length();) {
                int c = text.codePointAt(end);
                end += Character.charCount(c);
                for (int j = run.length; j > 0; j--) {
                    int count = lengths[j] = c == run[j - 1] ? lengths[j - 1] + 1 : 0;
                    if (end <= minEnd || count < 2 || (best != null && count < best.chars())) continue;
                    int start = text.offsetByCodePoints(end, -count);
                    if (best == null || count > best.chars() || start < best.index()) {
                        best = new Match(start, end - start, count);
                    }
                }
            }
        }
        return best;
    }

    private static Hit exactHit(Found f) {
        Part p = f.part();
        int index = f.match().index(), length = f.match().length();
        return new Hit(p.segment().id(), p.blockNo(), index - p.base(), length, true,
                p.segment().understanding().summary(), snippet(p.text(), index, length));
    }

    private static Hit related(Segment segment, Set<String> terms) {
        Part best = null;
        int bestScore = -1;
        for (Part part : parts(segment)) {
            int score = score(part.lower().substring(part.base()), terms);
            if (score > bestScore) { bestScore = score; best = part; }
        }
        String body = best.text().substring(best.base());
        return new Hit(segment.id(), best.blockNo(), 0, 0, false, segment.understanding().summary(), PageEvidence.of(body, "", terms));
    }

    /** 与 PageEvidence 相同的词窗口计分：某个查询词前 30、后 60 字内出现的查询词个数，取最大。 */
    private static int score(String lower, Set<String> terms) {
        int best = 0;
        for (String term : terms) {
            int pos = lower.indexOf(term);
            if (pos < 0) continue;
            String window = lower.substring(Math.max(0, pos - 30), Math.min(lower.length(), pos + 60));
            best = Math.max(best, (int) terms.stream().filter(window::contains).count());
        }
        return best;
    }

    /** 以命中处为中心截摘录：前 30、后 50 个 UTF-16 单位，不拆代理对。 */
    static String snippet(String text, int index, int length) {
        int start = Math.max(0, index - 30), end = Math.min(text.length(), index + length + 50);
        if (start > 0 && Character.isLowSurrogate(text.charAt(start))) start--;
        if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) end++;
        return (start > 0 ? "…" : "") + text.substring(start, end) + (end < text.length() ? "…" : "");
    }
}
