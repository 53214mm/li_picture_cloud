package com.li.lipicturecloud.application.recall;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class PdfPageHitsTest {
    private RecallHit hit(int page, double lexical) { return new RecallHit(page,1,1,1,1,lexical); }
    private final Map<Long,Integer> pages=Map.of(1L,1,2L,2,3L,3,4L,4,5L,5,6L,6,7L,7);
    @Test void listsEligiblePagesInPageOrder() {
        var chosen=PdfPageHits.select(List.of(hit(5,1),hit(2,.8),hit(3,.79)),pages);
        assertThat(chosen.shown()).extracting(PdfPageHits.Page::pageNo).containsExactly(2,5);
    }
    @Test void semanticOnlyReturnsBest() {
        assertThat(PdfPageHits.select(List.of(hit(4,0),hit(1,0)),pages).shown())
                .extracting(PdfPageHits.Page::pageNo).containsExactly(4);
    }
    @Test void keepsBestAmongFiveAndCountsOverflow() {
        var chosen=PdfPageHits.select(List.of(hit(7,0),hit(2,1),hit(1,1),hit(3,1),hit(6,1),hit(4,1),hit(5,1)),pages);
        assertThat(chosen.shown()).extracting(PdfPageHits.Page::pageNo).containsExactly(1,2,3,6,7);
        assertThat(chosen.more()).isEqualTo(2);
    }
}
