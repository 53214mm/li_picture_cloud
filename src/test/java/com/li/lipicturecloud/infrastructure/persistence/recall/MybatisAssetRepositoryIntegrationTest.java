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
import static org.assertj.core.api.Assertions.*;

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
        assertThat(assets.findDue(NOW, 1, AssetKind.IMAGE)).contains(id);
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
        long segment = assets.replaceSegmentIfClaimed(id, "t1", CONTENT, "m", "v").orElseThrow().segmentId();
        assertThat(assets.findSegmentsByIds(List.of(segment)).get(segment).understanding()).isEqualTo(CONTENT);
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

    static final Understanding P1 = new Understanding("第一页正文", "", "", "", List.of());
    static final Understanding P4 = new Understanding("紫藤折纸调度法", "", "", "", List.of());

    long pdf(long documentId) {
        return assets.createDocumentPending(documentId, 5, 99, "开题报告.pdf", NOW.minusSeconds(60));
    }

    @Test void documentAssetIsPendingPdfAndOnePerDocument() {
        long id = pdf(7);
        Asset a = assets.findById(id).orElseThrow();
        assertThat(a.kind()).isEqualTo(AssetKind.PDF);
        assertThat(a.origin()).isEqualTo(AssetOrigin.CLOUD);
        assertThat(a.documentId()).isEqualTo(7L);
        assertThat(a.pictureId()).isNull();
        assertThat(a.fileName()).isEqualTo("开题报告.pdf");
        assertThat(a.status()).isEqualTo(PENDING);
        assertThat(assets.findByDocumentId(7)).map(Asset::id).contains(id);
        assertThatThrownBy(() -> pdf(7)).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
    }

    @Test void readyPageCountsUseOnlyCurrentSegmentsOfRequestedReadyDocuments() {
        long partial = pdf(7);
        long processing = pdf(8);
        long other = pdf(9);
        var drafts = List.of(1, 2, 3, 5).stream()
                .map(n -> new AssetRepository.SegmentDraft(n, CONTENT, "flash", "v1")).toList();
        for (long id : List.of(partial, processing, other)) {
            assertThat(assets.claim(id, "t1", NOW, NOW.plusSeconds(300))).isTrue();
            assertThat(assets.replaceSegmentsIfClaimed(id, "t1", drafts)).isPresent();
        }
        assertThat(assets.markReady(partial, "t1")).isTrue();
        assertThat(assets.markReady(other, "t1")).isTrue();

        assertThat(assets.readyPagesByDocumentIds(List.of(7L, 8L))).containsOnly(entry(7L, 4));
        assertThat(assets.readyPagesByDocumentIds(List.of(7L, 8L, 9L)))
                .containsOnly(entry(7L, 4), entry(9L, 4));
        assertThat(assets.readyPagesByDocumentIds(List.of())).isEmpty();
    }

    @Test void replaceSegmentsWritesEveryPageInOrderAndReplacesOldOnes() {
        long id = pdf(7);
        assets.claim(id, "t1", NOW, NOW.plusSeconds(300));
        var first = assets.replaceSegmentsIfClaimed(id, "t1", List.of(
                new AssetRepository.SegmentDraft(1, P1, "pdfbox", "pdf-text-v1"),
                new AssetRepository.SegmentDraft(4, P4, "flash", "full-v2"))).orElseThrow();
        assertThat(first.segmentIds()).hasSize(2);
        assertThat(first.replacedSegmentIds()).isEmpty();
        assertThat(assets.findSegment(id, 4).orElseThrow().understanding().text()).isEqualTo("紫藤折纸调度法");
        var second = assets.replaceSegmentsIfClaimed(id, "t1", List.of(
                new AssetRepository.SegmentDraft(2, P1, "pdfbox", "pdf-text-v1"))).orElseThrow();
        assertThat(second.replacedSegmentIds()).containsExactlyInAnyOrderElementsOf(first.segmentIds());
        assertThat(assets.findSegment(id, 4)).isEmpty();
        assertThat(assets.replaceSegmentsIfClaimed(id, "wrong", List.of(
                new AssetRepository.SegmentDraft(3, P1, "pdfbox", "pdf-text-v1")))).isEmpty();
    }

    @Test void findSegmentsByIdsReturnsAnyPageKeyedBySegmentId() {
        long id = pdf(7);
        assets.claim(id, "t1", NOW, NOW.plusSeconds(300));
        var w = assets.replaceSegmentsIfClaimed(id, "t1", List.of(
                new AssetRepository.SegmentDraft(1, P1, "pdfbox", "v"),
                new AssetRepository.SegmentDraft(4, P4, "pdfbox", "v"))).orElseThrow();
        var found = assets.findSegmentsByIds(w.segmentIds());
        assertThat(found.get(w.segmentIds().get(1)).pageNo()).isEqualTo(4);
        assertThat(assets.findSegmentsByIds(List.of())).isEmpty();
    }

    @Test void extendLeaseOnlyWorksForCurrentClaim() {
        long id = pdf(7);
        assets.claim(id, "t1", NOW, NOW.plusSeconds(5));
        assertThat(assets.extendLease(id, "t1", NOW.plusSeconds(600))).isTrue();
        assertThat(assets.releaseExpiredLeases(NOW.plusSeconds(60))).isZero();
        assertThat(assets.extendLease(id, "other", NOW.plusSeconds(600))).isFalse();
        assets.markDeletingByDocument(7);
        assertThat(assets.extendLease(id, "t1", NOW.plusSeconds(600))).isFalse();
        assertThat(assets.findById(id).orElseThrow().status()).isEqualTo(DELETING);
    }

    @Test void dueWorkIsFilteredByKind() {
        long image = pending(9), doc = pdf(7);
        assertThat(assets.findDue(NOW, 10, AssetKind.IMAGE)).contains(image).doesNotContain(doc);
        assertThat(assets.findDue(NOW, 10, AssetKind.PDF)).containsExactly(doc);
    }

    @Test void documentStatusIsReportedPerDocument() {
        long id = pdf(7);
        assertThat(assets.statusByDocumentIds(List.of(7L, 8L))).containsExactly(entry(7L, PENDING));
    }

    @Test void textDocumentsAreQueuedUnderTheirOwnKind() {
        long id = assets.createTextDocumentPending(70L, 5L, 99L, "会议纪要.docx", NOW);
        var asset = assets.findByDocumentId(70L).orElseThrow();
        assertThat(asset.id()).isEqualTo(id);
        assertThat(asset.kind()).isEqualTo(AssetKind.TEXT);
        assertThat(asset.status()).isEqualTo(AssetStatus.PENDING);
        assertThat(asset.fileName()).isEqualTo("会议纪要.docx");
        assertThat(assets.findDue(NOW.plusSeconds(1), 10, AssetKind.TEXT)).contains(id);
        assertThat(assets.findDue(NOW.plusSeconds(1), 10, AssetKind.PDF)).doesNotContain(id);
        assertThat(assets.statusByDocumentIds(List.of(70L))).containsEntry(70L, AssetStatus.PENDING);
        assertThat(assets.readyPagesByDocumentIds(List.of(70L))).isEmpty();      // 页数统计只针对 PDF
    }

    @Test void failCodesAreListedOnlyForFailedDocuments() {
        long failed = assets.createTextDocumentPending(71L, 5L, 99L, "a.txt", NOW);
        assets.createTextDocumentPending(72L, 5L, 99L, "b.txt", NOW);
        assertThat(assets.claim(failed, "t", NOW.plusSeconds(1), NOW.plusSeconds(300))).isTrue();
        assertThat(assets.markFailed(failed, "t", "SOURCE_ERROR")).isTrue();
        assertThat(assets.failCodesByDocumentIds(List.of(71L, 72L, 73L))).containsExactly(entry(71L, "SOURCE_ERROR"));
        assertThat(assets.failCodesByDocumentIds(List.of())).isEmpty();
        assertThat(assets.resetFailed(failed, NOW.plusSeconds(2))).isTrue();                // 重试即清除原因
        assertThat(assets.failCodesByDocumentIds(List.of(71L))).isEmpty();
    }
}
