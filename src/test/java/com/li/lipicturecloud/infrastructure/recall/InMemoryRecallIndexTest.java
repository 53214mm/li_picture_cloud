package com.li.lipicturecloud.infrastructure.recall;

import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.recall.AssetOrigin;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class InMemoryRecallIndexTest {
    private final RecallScope scope = new RecallScope(7, List.of(2L));
    private final InMemoryRecallIndex index = new InMemoryRecallIndex();
    private final float[] horizontal = {1, 0};
    private final float[] vertical = {0, 1};

    private IndexedSegment device(long id, long user) {
        return new IndexedSegment(id, 1L, AssetOrigin.DEVICE, user, null, Instant.EPOCH,
                Set.of("截图"), horizontal, vertical);
    }

    private List<RecallHit> search(int limit) {
        return index.search(scope, horizontal, Set.of("截图", "报错"), limit);
    }

    @Test void ranksByHybridScoreWithinVisibleScopeAndLimit() {
        var cloud = new IndexedSegment(12, 2, AssetOrigin.CLOUD, null, 2L, Instant.EPOCH,
                Set.of(), horizontal, horizontal);
        var foreign = new IndexedSegment(13, 3, AssetOrigin.CLOUD, null, 3L, Instant.EPOCH,
                Set.of("报错"), horizontal, horizontal);
        index.upsert(List.of(device(10,7), device(11,8), cloud, foreign));
        assertThat(search(5)).extracting(RecallHit::segmentId).containsExactly(12L,10L);
        assertThat(search(5).get(1).score()).isCloseTo(0.575, within(1e-6));
        assertThat(search(1)).hasSize(1);
    }

    @Test void removingOldVersionPreservesOtherSegmentsUntilAssetDeletion() {
        index.upsert(List.of(device(10,7),device(11,7)));
        index.removeSegments(List.of(10L, 30L));
        assertThat(search(5)).extracting(RecallHit::segmentId).containsExactly(11L);
        index.removeByAsset(1);
        assertThat(search(5)).isEmpty();
    }

    @Test void fiveSegmentsPerAssetLeaveRoomForOtherAssets() {
        for (int i=0;i<8;i++) index.upsert(List.of(device(100+i,7)));
        index.upsert(List.of(new IndexedSegment(200,2,AssetOrigin.CLOUD,null,2L,Instant.EPOCH,Set.of(),horizontal,vertical)));
        var hits=search(1000);
        assertThat(hits.stream().filter(h->h.assetId()==1)).hasSize(5);
        assertThat(hits).extracting(RecallHit::assetId).contains(2L);
    }
}
