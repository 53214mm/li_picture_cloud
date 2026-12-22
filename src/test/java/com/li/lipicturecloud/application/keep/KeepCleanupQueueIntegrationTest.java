package com.li.lipicturecloud.application.keep;

import com.li.lipicturecloud.domain.keep.*;
import com.li.lipicturecloud.infrastructure.persistence.keep.InMemoryKeepIndex;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class KeepCleanupQueueIntegrationTest extends KeepImageFixture {
    final KeepIndex index = spy(new InMemoryKeepIndex());

    void add(KeepRow key) {
        index.add(key.keepId(), key.rev(), owner, Set.of("a"), new float[]{1});
        tx.executeWithoutResult(s -> queue.add(List.of(key)));
    }
    void drain(int seconds) {
        try (var worker = new KeepCleaner(rows, queue, index, manager, Clock.offset(clock, Duration.ofSeconds(seconds)))) {
            worker.runOnce();
        }
    }
    @Test void removesQueuedRow() {
        var key = new KeepRow(1,2);
        add(key);
        drain(1);
        assertThat(queue.due(Instant.now().plusSeconds(120),500)).doesNotContain(key);
        assertThat(index.existing(List.of(key))).isEmpty();
    }
    @Test void neverRemovesCurrentRev() {
        var current = save(owner, cloud().id());
        var key = new KeepRow(current.id(), current.rev());
        add(key);
        drain(1);
        assertThat(index.existing(List.of(key))).containsExactly(key);
        unchanged(List.of(current));
    }
    @Test void pgDownBacksOffThenDrains() {
        var key = new KeepRow(3,2);
        add(key);
        doThrow(new IllegalStateException()).doCallRealMethod().when(index).remove(3,2);
        drain(1);
        assertThat(queue.attempts(key)).isOne();
        assertThat(queue.due(clock.instant().plusSeconds(2),500)).doesNotContain(key);
        assertThat(index.existing(List.of(key))).containsExactly(key);
        drain(65);
        assertThat(index.existing(List.of(key))).isEmpty();
    }
    @Test void survivesRestart() {
        var key = new KeepRow(4,2);
        add(key);
        try (var stopped = new KeepCleaner(rows, queue, index, manager, clock)) { stopped.close(); }
        assertThat(queue.due(clock.instant().plusSeconds(2),500)).contains(key);
        drain(1);
        assertThat(index.existing(List.of(key))).isEmpty();
    }
    @Test void repeatedRunIsHarmless() {
        var key = new KeepRow(5,2);
        add(key);
        drain(1);
        tx.executeWithoutResult(s -> queue.add(List.of(key)));
        drain(1);
        drain(1);
        assertThat(queue.due(clock.instant().plusSeconds(120),500)).doesNotContain(key);
        verify(index,times(2)).remove(5,2);
    }
    @Test void rekeptAssetSurvivesOldCleanup() {
        long asset = cloud().id();
        var old = save(owner,asset);
        var stale = new KeepRow(old.id(),old.rev());
        add(stale);
        rows.delete(old.id(),old.rev());
        var next = save(owner,asset);
        var live = new KeepRow(next.id(),next.rev());
        index.add(live.keepId(),live.rev(),owner,Set.of("a"),new float[]{1});
        drain(1);
        unchanged(List.of(next));
        assertThat(index.existing(List.of(live,stale))).containsExactly(live);
    }
    @Test void offThenOnDrainsBacklog() {
        var c = cloud();
        var k = save(owner,c.id());
        var key = new KeepRow(k.id(),k.rev());
        index.add(key.keepId(),key.rev(),owner,Set.of("a"),new float[]{1});
        var off = new com.li.lipicturecloud.application.recall.DisabledRecallAssets();
        off.setAssetRepository(assets);
        off.pictureRemoved(c.picture());
        cleared(List.of(k));
        drain(1);
        assertThat(queued(k)).isZero();
        assertThat(index.existing(List.of(key))).isEmpty();
    }
}
