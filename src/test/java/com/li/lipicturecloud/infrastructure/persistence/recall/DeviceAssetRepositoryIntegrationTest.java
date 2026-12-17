package com.li.lipicturecloud.infrastructure.persistence.recall;

import com.li.lipicturecloud.domain.recall.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class DeviceAssetRepositoryIntegrationTest {
    @Autowired AssetRepository assets;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    static final Instant NOW = Instant.parse("2026-12-16T05:00:00Z");
    static final String HASH = "c".repeat(64);
    static final Understanding CONTENT = new Understanding("text","editor","blue","test",List.of("one"));

    AssetRepository.DeviceWrite create(long source) {
        return assets.createDeviceProcessing(9,source,HASH,"a.png",NOW,80,60,CONTENT,"flash","brief");
    }

    @Test void createsProcessingDeviceAssetWithSegment() {
        var write = create(3);
        var a = assets.findDeviceAsset(3,HASH).orElseThrow();
        assertThat(a.id()).isEqualTo(write.assetId());
        assertThat(a.origin()).isEqualTo(AssetOrigin.DEVICE);
        assertThat(a.kind()).isEqualTo(AssetKind.IMAGE);
        assertThat(a.status()).isEqualTo(AssetStatus.PROCESSING);
        assertThat(a.leaseUntil()).isNull();
        assertThat(a.claimToken()).isNull();
        assertThat(a.spaceId()).isNull();
        assertThat(assets.findSegment(a.id(),1)).contains(
                new AssetSegment(write.segmentId(),a.id(),1,CONTENT,"flash","brief"));
    }

    @Test void uniquePerSourceAndHash() {
        var a=create(3);
        assertThat(create(4).assetId()).isNotEqualTo(a.assetId());
        assertThatThrownBy(() -> create(3)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test void deviceAssetsAreNeverDueForCloudWorker() {
        var a=create(3);
        var later=NOW.plusSeconds(86400);
        assets.releaseExpiredLeases(later);
        assertThat(assets.findDue(later,10,AssetKind.IMAGE)).doesNotContain(a.assetId());
        assertThat(assets.findById(a.assetId()).orElseThrow().status()).isEqualTo(AssetStatus.PROCESSING);
    }

    @Test void markReadyAndLookupByHashes() {
        var a=create(3);
        assertThat(assets.readyDeviceAssetsByHashes(3,List.of(HASH))).isEmpty();
        assertThat(assets.markDeviceReady(a.assetId())).isTrue();
        assertThat(assets.markDeviceReady(a.assetId())).isFalse();
        assertThat(assets.readyDeviceAssetsByHashes(3,List.of(HASH))).containsOnly(entry(HASH,a.assetId()));
        assertThat(assets.readyDeviceAssetsByHashes(4,List.of(HASH))).isEmpty();
        assertThat(assets.readyDeviceAssetsByHashes(3,List.of())).isEmpty();
        assets.deleteDeviceAsset(a.assetId());
        assertThat(assets.findDeviceAsset(3,HASH)).isPresent();
    }

    @Test void deleteDeviceAssetsRemovesReadyAndProcessingRowsAndSegments() {
        var a = create(3);
        var b = create(4);
        assets.markDeviceReady(a.assetId());
        assertThat(assets.findDeviceAssetRef(a.assetId())).contains(
                new AssetRepository.DeviceAssetRef(a.assetId(), 3, List.of(a.segmentId())));
        assertThat(assets.deleteDeviceAssets(List.of(a.assetId(), b.assetId()))).isEqualTo(2);
        assertThat(assets.findByIds(List.of(a.assetId(), b.assetId()))).isEmpty();
        assertThat(assets.findSegmentsByIds(List.of(a.segmentId(), b.segmentId()))).isEmpty();
        assertThat(assets.deleteDeviceAssets(List.of())).isZero();
    }

    @Test void deleteDeviceAssetsNeverTouchesCloudAssets() {
        long cloud = assets.upsertCloudPending(777, 20, 9, NOW, 80, 60).assetId();
        var due = assets.findById(cloud).orElseThrow().nextAttemptAt().plusSeconds(1);
        assertThat(assets.claim(cloud, "t1", due, due.plusSeconds(60))).isTrue();
        var seg = assets.replaceSegmentIfClaimed(cloud, "t1", CONTENT, "flash", "full").orElseThrow();
        assertThat(assets.findDeviceAssetRef(cloud)).isEmpty();
        assertThat(assets.deleteDeviceAssets(List.of(cloud, create(3).assetId()))).isOne();
        assertThat(assets.findById(cloud)).isPresent();
        assertThat(assets.findSegment(cloud,1).orElseThrow().id()).isEqualTo(seg.segmentId());
    }

    @Test void refsOfSourceAreLimitedAndOrdered() {
        var first = create(3);
        create(4);
        var last = assets.createDeviceProcessing(9,3,"d".repeat(64),"b.png",NOW,80,60,CONTENT,"flash","brief");
        var refs = assets.deviceAssetRefsOfSource(3, 200);
        assertThat(refs).extracting(AssetRepository.DeviceAssetRef::assetId)
                .containsExactly(first.assetId(), last.assetId());
        assertThat(refs.getFirst().segmentIds()).containsExactly(first.segmentId());
        assertThat(assets.deviceAssetRefsOfSource(3, 1)).containsExactly(refs.getFirst());
        assertThat(assets.deviceAssetRefsOfSource(3, 0)).isEmpty();
    }

    @Test void staleProcessingRechecksAgeAndStatusUnderLockBeforeTouchingPg() {
        var stale = create(3);
        var recent = create(4);
        var recovered = create(5);
        var cutoff = NOW.minusSeconds(3600);
        for (var row : List.of(stale, recovered)) {
            jdbc.update("UPDATE asset SET updateTime=? WHERE id=?",java.sql.Timestamp.from(NOW.minusSeconds(3660)),row.assetId());
        }
        jdbc.update("UPDATE asset SET updateTime=? WHERE id=?",java.sql.Timestamp.from(NOW.minusSeconds(3540)),recent.assetId());
        assertThat(assets.staleDeviceProcessing(cutoff,500)).extracting(AssetRepository.DeviceAssetRef::assetId)
                .containsExactly(stale.assetId(), recovered.assetId());
        assertThat(assets.markDeviceReady(recovered.assetId())).isTrue();
        assertThat(assets.deleteStaleDeviceProcessing(recovered.assetId(),cutoff,ids -> fail("ready"))).isFalse();
        assertThat(assets.deleteStaleDeviceProcessing(recent.assetId(),cutoff,ids -> fail("recent"))).isFalse();
        assertThat(assets.readyDeviceSegmentIdsAfter(0,500)).contains(recovered.segmentId()).doesNotContain(stale.segmentId());
        assertThat(assets.existingSegmentIds(List.of(stale.segmentId(),recovered.segmentId())))
                .containsExactlyInAnyOrder(stale.segmentId(),recovered.segmentId());
        assertThat(assets.deleteStaleDeviceProcessing(stale.assetId(),cutoff,ids -> {
            assertThat(ids).containsExactly(stale.segmentId());
            assertThat(assets.findById(stale.assetId())).isPresent();
        })).isTrue();
        assertThat(assets.findById(stale.assetId())).isEmpty();
        assertThat(assets.findSegment(stale.assetId(),1)).isEmpty();
        assertThat(assets.findById(recovered.assetId())).isPresent();
    }

    @Test void failedPgCleanupKeepsStaleProcessingRows() {
        var stale = create(3);
        jdbc.update("UPDATE asset SET updateTime=? WHERE id=?",java.sql.Timestamp.from(NOW.minusSeconds(3660)),stale.assetId());
        assertThatThrownBy(() -> assets.deleteStaleDeviceProcessing(stale.assetId(),NOW.minusSeconds(3600),
                ids -> { throw new IllegalStateException(); })).isInstanceOf(IllegalStateException.class);
        assertThat(assets.findById(stale.assetId())).isPresent();
        assertThat(assets.findSegment(stale.assetId(),1)).isPresent();
    }

    @Test void deleteRemovesSegmentToo() {
        var a=create(3);
        assets.deleteDeviceAsset(a.assetId());
        assertThat(assets.findById(a.assetId())).isEmpty();
        assertThat(assets.findSegment(a.assetId(),1)).isEmpty();
    }
}
