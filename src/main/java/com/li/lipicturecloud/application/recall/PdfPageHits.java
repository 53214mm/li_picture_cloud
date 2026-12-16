package com.li.lipicturecloud.application.recall;

import java.util.*;

public final class PdfPageHits {
    static final double RATIO = 0.8;
    static final int MAX_PAGES = 5;
    public record Page(long segmentId, int pageNo) { }
    public record Selection(List<Page> shown, int more) { }
    /** hits：同一个素材的命中段，已按分数从高到低排好。 */
    public static Selection select(List<RecallHit> hits, Map<Long, Integer> pageNoOf) {
        var chosen = eligible(hits);
        int more = Math.max(0, chosen.size() - MAX_PAGES);
        List<Page> pages = chosen.stream().limit(MAX_PAGES)
                .map(h -> new Page(h.segmentId(), pageNoOf.get(h.segmentId())))
                .sorted(Comparator.comparingInt(Page::pageNo)).toList();
        return new Selection(pages, more);
    }
    static List<RecallHit> eligible(List<RecallHit> hits) {
        if (hits.isEmpty()) return List.of();
        RecallHit best = hits.getFirst();
        double top = hits.stream().mapToDouble(RecallHit::lexical).max().orElse(0);
        List<RecallHit> chosen = new ArrayList<>();
        chosen.add(best);
        if (top > 0) for (RecallHit h : hits) if (h != best && h.lexical() >= top * RATIO) chosen.add(h);
        return chosen;
    }
}
