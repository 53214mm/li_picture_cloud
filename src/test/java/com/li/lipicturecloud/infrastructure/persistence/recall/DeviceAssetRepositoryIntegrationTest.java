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

    @Test void deleteRemovesSegmentToo() {
        var a=create(3);
        assets.deleteDeviceAsset(a.assetId());
        assertThat(assets.findById(a.assetId())).isEmpty();
        assertThat(assets.findSegment(a.assetId(),1)).isEmpty();
    }
}
