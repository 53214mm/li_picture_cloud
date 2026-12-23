package com.li.lipicturecloud.application.recall;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.li.lipicturecloud.application.keep.KeepDatabaseFixture;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import com.li.lipicturecloud.domain.recall.Understanding;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class CloudSegmentSweeperTest extends KeepDatabaseFixture {
    @Autowired AssetRepository assets;
    @Autowired PlatformTransactionManager transactions;
    @Autowired JdbcTemplate db;
    final NavigableSet<Long> ids = new TreeSet<>();
    final RecallIndex index = mock(RecallIndex.class);
    final long picture = IdWorker.getId();
    final DisabledRecallAssets off = new DisabledRecallAssets();
    CloudSegmentSweeper job;

    @BeforeEach void setUp() {
        off.setAssetRepository(assets);
        doAnswer(c -> {
            ids.removeAll(c.<Collection<Long>>getArgument(0));
            return null;
        }).when(index).removeSegments(anyCollection());
        job = new CloudSegmentSweeper(this::page, assets, index);
    }

    @AfterEach void stop() { job.close(); }

    List<Long> page(long after, int limit) {
        assertThat(limit).isEqualTo(500);
        return ids.tailSet(after, false).stream().limit(limit).toList();
    }

    long publish(long pictureId) {
        long id = assets.upsertCloudPending(pictureId, 4, 7, Instant.now(), 20, 10).assetId();
        var now = Instant.now().plusSeconds(5);
        assertThat(assets.claim(id, "work", now, now.plusSeconds(60))).isTrue();
        var u = new Understanding("", "", "", "sample", List.of());
        long segment = assets.replaceSegmentIfClaimed(id, "work", u, "fixture", "v").orElseThrow().segmentId();
        ids.add(segment);
        assertThat(assets.markReady(id, "work")).isTrue();
        return segment;
    }

    void replace() { off.pictureStored(picture, 4L, 7, Instant.now(), 50, 40, true); }

    @Test void removesSegmentReplacedWhileOff() {
        long old = publish(picture);
        replace();
        assertThat(ids).containsExactly(old);
        assertThat(job.runOnce()).isTrue();
        assertThat(ids).isEmpty();
        verify(index).removeSegments(List.of(old));
    }

    @Test void keepsCurrentSegment() {
        long current = publish(picture);
        assertThat(job.runOnce()).isTrue();
        assertThat(ids).containsExactly(current);
        verifyNoInteractions(index);
    }

    @Test void replaceNotCommittedKeepsOld() {
        long old = publish(picture);
        try (var reader = Executors.newSingleThreadExecutor()) {
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                replace();
                assertThat(assets.existingSegmentIds(List.of(old))).isEmpty();
                try {
                    assertThat(reader.submit(job::runOnce).get(10, TimeUnit.SECONDS)).isTrue();
                } catch (Exception e) { throw new AssertionError(e); }
                assertThat(ids).containsExactly(old);
            });
        }
        assertThat(job.runOnce()).isTrue();
        assertThat(ids).isEmpty();
    }

    @Test void rolledBackReplaceKeepsOld() {
        long old = publish(picture);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            replace();
            status.setRollbackOnly();
        });
        assertThat(job.runOnce()).isTrue();
        assertThat(ids).containsExactly(old);
    }

    @Test void titleEditKeepsSegment() {
        long current = publish(picture);
        db.update("INSERT INTO picture(id,userId,spaceId,url,name) VALUES (?,7,4,'fixture','before')", picture);
        assertThat(db.update("UPDATE picture SET name='after' WHERE id=?", picture)).isOne();
        assertThat(job.runOnce()).isTrue();
        assertThat(ids).containsExactly(current);
    }

    @Test void independentCopyUntouched() {
        publish(picture);
        long copy = publish(IdWorker.getId());
        replace();
        assertThat(job.runOnce()).isTrue();
        assertThat(ids).containsExactly(copy);
    }

    @Test void readsPgBeforeMySql() {
        ids.add(12L);
        var order = new ArrayList<String>();
        var repository = mock(AssetRepository.class);
        when(repository.existingSegmentIds(anyCollection())).thenAnswer(c -> {
            order.add("mysql");
            assertThat(c.<Collection<Long>>getArgument(0)).containsExactly(12L);
            return assets.existingSegmentIds(c.getArgument(0));
        });
        try (var task = new CloudSegmentSweeper((after, limit) -> {
            order.add("pg");
            var snapshot = page(after, limit);
            publish(picture);
            return snapshot;
        }, repository, index)) {
            assertThat(task.runOnce()).isTrue();
        }
        assertThat(order).containsExactly("pg", "mysql");
        assertThat(ids).containsExactly(assets.findSegment(assets.findByPictureId(picture).orElseThrow().id(), 1)
                .orElseThrow().id());
    }

    @Test void refusesAnAmbientTransaction() {
        ids.add(13L);
        new TransactionTemplate(transactions).executeWithoutResult(s -> assertThat(job.runOnce()).isFalse());
        verifyNoInteractions(index);
    }

    @ParameterizedTest @ValueSource(ints = {21, 500, 501, 1000})
    @ExtendWith(OutputCaptureExtension.class)
    void noMatchingDatabaseBlocksEveryPage(int count, CapturedOutput output) {
        LongStream.rangeClosed(1, count).forEach(ids::add);
        assertThat(job.runOnce()).isTrue();
        assertThat(ids).hasSize(count);
        verifyNoInteractions(index);
        assertThat(output.getAll().lines().filter(l -> l.contains("cloud_segment_sweep"))).singleElement()
                .asString().contains("WARN", "scanned=" + count + " removed=0", "NO_MATCH");
        long live = publish(picture);
        assertThat(job.runOnce()).isTrue();
        assertThat(ids).containsExactly(live);
    }

    @Test void twentyOrphansAreAllowedButDoNotValidateTheNextPass() {
        LongStream.rangeClosed(1, 20).forEach(ids::add);
        assertThat(job.runOnce()).isTrue();
        assertThat(ids).isEmpty();
        LongStream.rangeClosed(21, 41).forEach(ids::add);
        assertThat(job.runOnce()).isTrue();
        assertThat(ids).hasSize(21);
    }

    @Test void firstLiveIdMayBeOnTheSecondPage() {
        LongStream.rangeClosed(1, 500).forEach(ids::add);
        long live = publish(picture);
        var reads = new ArrayList<Long>();
        try (var task = new CloudSegmentSweeper((after, limit) -> {
            if (reads.size() == 1) verifyNoInteractions(index);
            reads.add(after);
            return page(after, limit);
        }, assets, index)) {
            assertThat(task.runOnce()).isTrue();
        }
        assertThat(reads).startsWith(0L, 500L);
        assertThat(ids).containsExactly(live);
    }

    @Test void resumesFailedPage() {
        long live = publish(picture);
        LongStream.rangeClosed(live + 1, live + 500).forEach(ids::add);
        var reads = new ArrayList<Long>();
        try (var task = new CloudSegmentSweeper((after, limit) -> {
            reads.add(after);
            if (reads.size() == 2) throw new IllegalStateException();
            return page(after, limit);
        }, assets, index)) {
            assertThat(task.runOnce()).isFalse();
            assertThat(ids).containsExactly(live, live + 500);
            assertThat(task.runOnce()).isTrue();
            assertThat(task.runOnce()).isTrue();
        }
        assertThat(reads).containsExactly(0L, live + 499, live + 499, 0L);
        assertThat(ids).containsExactly(live);
    }

    @Test void guardProbeFailureCannotReleaseAnyEarlierPage() {
        LongStream.rangeClosed(1, 501).forEach(ids::add);
        var reads = new ArrayList<Long>();
        try (var task = new CloudSegmentSweeper((after, limit) -> {
            reads.add(after);
            if (reads.size() == 2) throw new IllegalStateException();
            return page(after, limit);
        }, assets, index)) {
            assertThat(task.runOnce()).isFalse();
            assertThat(task.runOnce()).isTrue();
        }
        assertThat(reads).containsExactly(0L, 500L, 500L);
        verifyNoInteractions(index);
    }

    @Test void failedDeleteIsRetriedOnTheSamePage() {
        long live = publish(picture);
        LongStream.rangeClosed(live + 1, live + 500).forEach(ids::add);
        doThrow(new IllegalStateException()).doAnswer(c -> ids.removeAll(c.getArgument(0)))
                .when(index).removeSegments(anyCollection());
        assertThat(job.runOnce()).isFalse();
        assertThat(ids).hasSize(501);
        assertThat(job.runOnce()).isTrue();
        assertThat(ids).containsExactly(live);
    }

    @Test void mySqlFailureRemovesNothing() {
        ids.add(13L);
        var unavailable = mock(AssetRepository.class);
        when(unavailable.existingSegmentIds(anyCollection())).thenThrow(new IllegalStateException());
        try (var task = new CloudSegmentSweeper(this::page, unavailable, index)) {
            assertThat(task.runOnce()).isFalse();
        }
        verifyNoInteractions(index);
    }

    @Test void reachesRow10001() {
        long live = publish(picture);
        LongStream.rangeClosed(live + 1, live + 10000).forEach(ids::add);
        assertThat(job.runOnce()).isTrue();
        assertThat(ids).containsExactly(live);
    }

    @Test void secondRunRemovesNothing() {
        ids.add(13L);
        assertThat(job.runOnce()).isTrue();
        assertThat(job.runOnce()).isTrue();
        verify(index, only()).removeSegments(List.of(13L));
    }

    @Test void closeDuringReadPreventsDelete() {
        ids.add(13L);
        var repository = mock(AssetRepository.class);
        try (var task = new CloudSegmentSweeper(this::page, repository, index)) {
            when(repository.existingSegmentIds(anyCollection())).thenAnswer(c -> {
                task.close();
                return Set.of();
            });
            assertThat(task.runOnce()).isFalse();
        }
        verifyNoInteractions(index);
    }

    @Test void retryDelays() {
        assertThat(CloudSegmentSweeper.delayMinutes(true)).isEqualTo(60);
        assertThat(CloudSegmentSweeper.delayMinutes(false)).isEqualTo(10);
    }

    @Test @ExtendWith(OutputCaptureExtension.class)
    void logsOnlyCounts(CapturedOutput output) {
        ids.add(987654321L);
        doThrow(new IllegalStateException("private-terms")).when(index).removeSegments(anyCollection());
        assertThat(job.runOnce()).isFalse();
        assertThat(output.getAll().lines().filter(l -> l.contains("cloud_segment_sweep"))).singleElement()
                .asString().containsPattern("scanned=1 removed=0 done=false ms=\\d+.*IllegalStateException")
                .doesNotContain("987654321", "private-terms");
    }
}
