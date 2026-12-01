package com.li.lipicturecloud.infrastructure.persistence.recall;

import com.li.lipicturecloud.domain.recall.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static com.li.lipicturecloud.domain.recall.AssetStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class MybatisAssetRepositoryIntegrationTest {
    private static final Instant NOW = Instant.parse("2030-01-01T10:00:00Z");
    private static final Understanding CONTENT = new Understanding("字", "", "风景", "", List.of("山", "云"));

    @Autowired AssetRepository assets;
    @Autowired JdbcTemplate jdbc;

    long pending(long picture) {
        return assets.upsertCloudPending(picture, 5, 99, NOW.minusSeconds(60), 16, 9).assetId();
    }

    @Test void replacingPictureResetsSameAssetAndRemovesOldSegment() {
        long id = pending(9);
        assertThat(assets.findByPictureId(9).orElseThrow().status()).isEqualTo(PENDING);
        assertThat(assets.claim(id, "t1", NOW, NOW.plusSeconds(300))).isTrue();
        assertThat(assets.replaceSegmentIfClaimed(id, "t1", CONTENT, "m", "v")).isPresent();
        assertThat(pending(9)).isEqualTo(id);
        Asset asset = assets.findById(id).orElseThrow();
        assertThat(asset.status()).isEqualTo(PENDING);
        assertThat(asset.attempts()).isZero();
        assertThat(assets.findSegment(id, 1)).isEmpty();
    }

    @Test void onlyOneWorkerCanClaimDueWork() {
        long id = pending(9);
        assertThat(assets.findDue(NOW, 1)).contains(id);
        assertThat(assets.claim(id, "t1", NOW, NOW.plusSeconds(5))).isTrue();
        assertThat(assets.findById(id).orElseThrow().attempts()).isOne();
        assertThat(assets.claim(id, "t1", NOW, NOW.plusSeconds(5))).isFalse();
        assets.markRetry(id, "t1", "BUSY", NOW.plusSeconds(20));
        assertThat(assets.claim(id, "t1", NOW, NOW.plusSeconds(5))).isFalse();
    }

    @Test void onlyExpiredLeasesReturnToQueue() {
        long a = pending(9), b = pending(10);
        assets.claim(a, "t1", NOW, NOW.plusSeconds(5));
        assets.claim(b, "t1", NOW, NOW.plusSeconds(60));
        assertThat(assets.releaseExpiredLeases(NOW.plusSeconds(10))).isOne();
        assertThat(assets.findById(a).orElseThrow().status()).isEqualTo(PENDING);
        assertThat(assets.findById(b).orElseThrow().status()).isEqualTo(PROCESSING);
    }

    @Test void segmentsRequireActiveProcessingAndPreserveKeywords() {
        long id = pending(9);
        assertThat(assets.replaceSegmentIfClaimed(id, "t1", CONTENT, "m", "v")).isEmpty();
        assets.claim(id, "t1", NOW, NOW.plusSeconds(5));
        assets.replaceSegmentIfClaimed(id, "t1", CONTENT, "m", "v");
        assertThat(assets.findFirstSegments(List.of(id)).get(id).understanding()).isEqualTo(CONTENT);
    }

    @Test void completionAndManualRetryRequireExpectedStatus() {
        long id = pending(9);
        assertThat(assets.markReady(id, "t1")).isFalse();
        assertThat(assets.resetFailed(id, NOW)).isFalse();
        assets.claim(id, "t1", NOW, NOW.plusSeconds(5));
        assets.markFailed(id, "t1", "REJECTED");
        assertThat(assets.resetFailed(id, NOW)).isTrue();
        assertThat(assets.findById(id).orElseThrow().attempts()).isZero();
        assets.claim(id, "t1", NOW, NOW.plusSeconds(5));
        assertThat(assets.markReady(id, "t1")).isTrue();
    }

    @Test void removesOnlyDeletingAssetsAndTheirSegments() {
        long a = pending(9), b = pending(10);
        assets.claim(a, "t1", NOW, NOW.plusSeconds(5));
        assets.replaceSegmentIfClaimed(a, "t1", CONTENT, "m", "v");
        assets.markDeletingByPicture(9);
        assertThat(assets.findDeleting(5)).containsExactly(a);
        assets.markDeletingBySpace(5);
        assertThat(assets.findDeleting(5)).containsExactlyInAnyOrder(a,b);
        assets.deleteIfDeleting(a);
        assertThat(assets.findById(a)).isEmpty();
        assertThat(assets.findSegment(a,1)).isEmpty();
    }

    @Test void countsOnlyVisibleCloudAndOwnedDeviceWork() {
        long id = pending(9);
        jdbc.update("INSERT INTO asset(id,kind,origin,ownerUserId,capturedAt,status) VALUES(80,'IMAGE','DEVICE',88,CURRENT_TIMESTAMP,'PENDING')");
        assertThat(assets.statusByPictureIds(List.of(9L))).containsEntry(9L, PENDING);
        assertThat(assets.countUnready(88,List.of(5L))).isEqualTo(2);
        assertThat(assets.countUnready(99,List.of())).isZero();
        assets.claim(id, "t1", NOW, NOW.plusSeconds(5));
        assets.markReady(id, "t1");
        assertThat(assets.countUnready(88,List.of(5L))).isOne();
    }

    @Test void onlyCurrentTokenCanFinish() {
        long id = pending(9);
        assets.claim(id, "t1", NOW, NOW.plusSeconds(60));
        assertThat(assets.markReady(id, "t2")).isFalse();
        assertThat(assets.markReady(id, "t1")).isTrue();
        assertThat(assets.findById(id).orElseThrow().claimToken()).isNull();
    }

    @Test void oldWorkerCannotWriteAfterReplacementAndReclaim() {
        long id = pending(9);
        assets.claim(id, "t1", NOW, NOW.plusSeconds(60));
        pending(9);
        assets.claim(id, "t2", NOW, NOW.plusSeconds(60));
        assertThat(assets.replaceSegmentIfClaimed(id, "t1", CONTENT, "m", "v")).isEmpty();
        assertThat(assets.markReady(id, "t1")).isFalse();
        assertThat(assets.markFailed(id, "t1", "FAIL")).isFalse();
        assertThat(assets.markRetry(id, "t1", "FAIL", NOW)).isFalse();
        assertThat(assets.markDeletingIfClaimed(id, "t1")).isFalse();
        Asset asset = assets.findById(id).orElseThrow();
        assertThat(asset.status()).isEqualTo(PROCESSING);
        assertThat(asset.claimToken()).isEqualTo("t2");
    }

    @Test void writingAgainProducesNewVersionAndNamesReplacedSegment() {
        long id = pending(9);
        assets.claim(id, "t1", NOW, NOW.plusSeconds(60));
        var first = assets.replaceSegmentIfClaimed(id, "t1", CONTENT, "m", "v").orElseThrow();
        var second = assets.replaceSegmentIfClaimed(id, "t1", CONTENT, "m", "v").orElseThrow();
        assertThat(second.segmentId()).isNotEqualTo(first.segmentId());
        assertThat(second.replacedSegmentIds()).containsExactly(first.segmentId());
        assertThat(assets.findSegment(id, 1).orElseThrow().id()).isEqualTo(second.segmentId());
    }

    @Test void replacementNamesOnlyRemovedVersions() {
        var inserted = assets.upsertCloudPending(9, 5, 99, NOW, 16, 9);
        assertThat(inserted.created()).isTrue();
        assets.claim(inserted.assetId(), "t1", NOW, NOW.plusSeconds(60));
        var first = assets.replaceSegmentIfClaimed(inserted.assetId(), "t1", CONTENT, "m", "v").orElseThrow();
        var updated = assets.upsertCloudPending(9, 5, 99, NOW, 4, 3);
        assertThat(updated.created()).isFalse();
        assertThat(updated.removedSegmentIds()).containsExactly(first.segmentId());
    }

    @Test void onlyCurrentReadySegmentIdsSurvive() {
        long id = pending(9);
        assets.claim(id, "t1", NOW, NOW.plusSeconds(60));
        long old = assets.replaceSegmentIfClaimed(id, "t1", CONTENT, "m", "v").orElseThrow().segmentId();
        assertThat(assets.existingReadySegments(List.of(old))).isEmpty();
        long current = assets.replaceSegmentIfClaimed(id, "t1", CONTENT, "m", "v").orElseThrow().segmentId();
        assets.markReady(id, "t1");
        assertThat(assets.existingReadySegments(List.of(old, current))).containsExactly(current);
    }

    @Test void cleanupCannotDeleteActiveWork() {
        long id = pending(9);
        assets.claim(id, "t1", NOW, NOW.plusSeconds(60));
        assets.replaceSegmentIfClaimed(id, "t1", CONTENT, "m", "v");
        assertThat(assets.deleteIfDeleting(id, () -> { throw new AssertionError("stale cleanup touched PG"); })).isFalse();
        assertThat(assets.findSegment(id, 1)).isPresent();
        assertThat(assets.findById(id)).isPresent();
    }

    @Test void controlCharactersFromModelCannotOverflowKeywordColumn() {
        long id = pending(9);
        assets.claim(id, "t1", NOW, NOW.plusSeconds(60));
        String noisy = "山" + String.valueOf((char) 1).repeat(30) + "云";
        Understanding content = new Understanding("", "", "", "", java.util.Collections.nCopies(12, noisy));
        assets.replaceSegmentIfClaimed(id, "t1", content, "m", "v").orElseThrow();
        assertThat(assets.findSegment(id, 1).orElseThrow().understanding().keywords())
                .hasSize(12).containsOnly("山云");
    }
}
