package com.li.lipicturecloud.infrastructure.persistence.keep;

import com.li.lipicturecloud.application.keep.KeepIndex;
import com.li.lipicturecloud.domain.keep.KeepRow;
import org.junit.jupiter.api.*;
import java.time.Duration;
import java.util.*;

import static org.assertj.core.api.Assertions.*;

abstract class KeepIndexContract {
    static final Set<String> TERMS = Set.of("a", "b");
    abstract KeepIndex index();
    static float[] vector(int axis) {
        var v = new float[1024];
        v[axis] = 1;
        return v;
    }

    @Test void addNeverOverwritesOtherRev() {
        var store = index();
        assertThat(store.add(1, 9, 7, TERMS, vector(0))).isOne();
        assertThat(store.add(1, 2, 7, TERMS, vector(0))).isOne();
        assertThat(store.add(1, 9, 8, TERMS, vector(1))).isZero();
        assertThat(store.search(7, vector(0), TERMS, 1, 10, null)).hasSize(2);
    }

    @Test void removeOnlyExactRev() {
        var store = index();
        store.add(2, 1, 8, TERMS, vector(0));
        store.add(2, 2, 8, TERMS, vector(0));
        store.add(3, 1, 8, TERMS, vector(0));
        assertThat(store.remove(2, 1)).isOne();
        assertThat(store.remove(2, 1)).isZero();
        assertThat(store.existing(List.of(new KeepRow(2,1),new KeepRow(2,2),new KeepRow(3,1),new KeepRow(3,2))))
                .containsExactlyInAnyOrder(new KeepRow(2,2), new KeepRow(3,1));
        assertThat(store.existing(List.of())).isEmpty();
    }

    @Test void searchOnlyOwnAboveThreshold() {
        var store = index();
        assertThat(store.add(4, 1, 9, Set.of("a"), vector(0))).isOne();
        assertThat(store.add(5, 1, 10, TERMS, vector(0))).isOne();
        assertThat(store.add(6, 1, 9, TERMS, vector(1))).isOne();
        assertThat(store.search(9, vector(0), TERMS, .875, 20, null))
                .containsExactly(new KeepIndex.Hit(4, 1, .875));
        assertThat(store.search(9, vector(0), Set.of(), .76, 20, null)).isEmpty();
    }

    @Test void searchContinuesAcrossEqualScores() {
        var store = index();
        for (int i=21; i>=1; i--) assertThat(store.add(7, i, 11, TERMS, vector(0))).isOne();
        assertThat(store.add(8, 1, 11, TERMS, vector(0))).isOne();
        assertThat(store.add(6, 2, 11, Set.of(), vector(0))).isOne();
        var first = store.search(11, vector(0), TERMS, .55, 20, null);
        assertThat(first).hasSize(20);
        for (int i=0; i<20; i++) assertThat(first.get(i)).isEqualTo(new KeepIndex.Hit(7,i+1,1));
        var rest = store.search(11, vector(0), TERMS, .55, 20, first.getLast());
        assertThat(rest).containsExactly(new KeepIndex.Hit(7,21,1), new KeepIndex.Hit(8,1,1), new KeepIndex.Hit(6,2,.75));
        assertThat(store.search(11, vector(0), TERMS, .55, 20, rest.getLast())).isEmpty();
    }

    @Test void pageSkipsYoungRows() {
        var store = index();
        store.add(100, 1, 12, TERMS, vector(0));
        store.add(100, 2, 12, TERMS, vector(0));
        assertThat(store.pageOlderThan(null, 100, Duration.ofMinutes(10))).isEmpty();
        assertThat(store.pageOlderThan(new KeepRow(100,1), 1, Duration.ZERO)).containsExactly(new KeepRow(100,2));
    }
}
