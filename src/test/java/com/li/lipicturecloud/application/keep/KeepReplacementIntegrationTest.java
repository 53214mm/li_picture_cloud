package com.li.lipicturecloud.application.keep;

import org.junit.jupiter.api.Test;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class KeepReplacementIntegrationTest extends KeepReplacementFixture {
    @Test void clearsAllUsers() {
        var other = save(member, original.id());
        tx.executeWithoutResult(s -> {
            replace(enabled);
            assertReset();
            cleared(List.of(old, other));
            verifyNoInteractions(ordinary, worker);
        });
        verify(ordinary).removeSegments(List.of(original.segment()));
        verify(worker).nudge();
        cleared(List.of(old, other));
    }

    @Test void rollbackKeepsKeepsAndIndex() {
        tx.executeWithoutResult(s -> {
            replace(enabled);
            assertReset();
            s.setRollbackOnly();
        });
        verifyNoInteractions(ordinary, worker);
        assertOriginal();
    }

    @Test void editTitleTagsAndReviewKeep() { editMetadata(enabled); }

    @Test void independentCopiesUntouched() {
        var copy = both(cloud().id());
        var local = both(local().id());
        replace(enabled);
        assertReset();
        unchanged(copy);
        unchanged(local);
    }

    @Test void oldSessionCannotKeepNewImage() {
        replace(enabled);
        assertStale();
        assertThat(finish(original.id())).isNotEqualTo(original.segment());
        assertStale();
        cleared(List.of(old));
    }

    @Test void oldSessionShowsNoKept() {
        replace(enabled);
        finish(original.id());
        assertThat(pg.existing(List.of(key(old)))).containsExactly(key(old));
        assertThat(kept(priorResult)).isEmpty();
        assertThat(kept(search())).isEmpty();
    }

    @Test void newImageCanBeKept() {
        replace(enabled);
        long next = finish(original.id());
        assertThat(kept(search())).isEmpty();
        choose(session(next));
        assertThat(kept(search())).containsExactly(original.id());
        assertThat(rows.find(owner, original.id()).orElseThrow().id()).isNotEqualTo(old.id());
    }

    @Test void lateCleanupKeepsNewKeep() {
        replace(enabled);
        choose(session(finish(original.id())));
        var current = rows.find(owner, original.id()).orElseThrow();
        assertThat(pg.existing(List.of(key(old), key(current)))).hasSize(2);
        drain();
        unchanged(List.of(current));
        assertThat(pg.existing(List.of(key(current)))).containsExactly(key(current));
        assertThat(kept(search())).containsExactly(original.id());
    }

    @Test void ordinaryIndexDownDoesNotRollBackReplacement() {
        doThrow(new IllegalStateException()).when(ordinary).removeSegments(List.of(original.segment()));
        tx.executeWithoutResult(s -> replace(enabled));
        assertReset();
        assertStale();
        verify(worker).nudge();
    }
}
