package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.mapper.DocumentMapper;
import com.li.lipicturecloud.mapper.PictureMapper;
import com.li.lipicturecloud.model.entity.Document;
import com.li.lipicturecloud.model.entity.Picture;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecallVisibilityTest {
    @Test void describeIsCalledOnceForDeviceAssets() {
        var detail = mock(DeviceSourceLookup.Detailed.class);
        var s = session(device(1,9,3), device(2,9,3), device(3,10,4), device(4,9,5));
        when(assets.existingReadySegments(anyCollection())).thenReturn(Set.of(101L,102L,103L));
        var current = new RecallVisibility(assets,pictures,documents,detail);
        assertThat(current.load(s,scope,s.rankedAssetIds()).assets()).isEmpty();
        verify(detail,only()).describe(9,Set.of(3L));
    }

    @Test void deviceViewIsKeptForVisibleAssets() {
        var detail = mock(DeviceSourceLookup.Detailed.class);
        var s = session(device(1,9,3),device(2,9,5));
        var source = new DeviceSourceView(3,42,"笔记本","PAUSED");
        when(detail.describe(9,Set.of(3L,5L))).thenReturn(Map.of(3L,source));
        var current = new RecallVisibility(assets,pictures,documents,detail);
        var visible = current.load(s,scope,s.rankedAssetIds());
        assertThat(visible.assets()).containsOnlyKeys(1L);
        assertThat(visible.sources()).containsExactly(entry(3L,source));
    }
    final AssetRepository assets = mock(AssetRepository.class);
    final PictureMapper pictures = mock(PictureMapper.class);
    final DocumentMapper documents = mock(DocumentMapper.class);
    final DeviceSourceLookup lookup = mock(DeviceSourceLookup.class);
    final RecallVisibility visibility = new RecallVisibility(assets, pictures, documents, lookup);
    final RecallScope scope = new RecallScope(9, List.of(4L));

    private Asset device(long id, long owner, long source) {
        return new Asset(id, AssetKind.IMAGE, AssetOrigin.DEVICE, owner, null, null, source, "hash", "file",
                Instant.EPOCH, 80,60,AssetStatus.READY,null,0,Instant.EPOCH,null,null,null);
    }

    private RecallSearch session(Asset... rows) {
        var ids = Arrays.stream(rows).map(Asset::id).toList();
        Map<Long,Long> segments = new HashMap<>();
        for (var id : ids) segments.put(id, id+100);
        when(assets.existingReadySegments(anyCollection())).thenReturn(Set.copyOf(segments.values()));
        when(assets.findByIds(ids)).thenReturn(List.of(rows));
        return new RecallSearch("old",9,"query",Instant.EPOCH,RecallSearch.View.ONE,ids,Map.of(),segments,0);
    }

    @Test void deviceAssetOfRevokedSourceIsHiddenEvenWhenReopeningOldResults() {
        var old = session(device(1,9,3),device(2,10,4));
        when(lookup.liveSources(Set.of(3L))).thenReturn(Set.of(3L)).thenReturn(Set.of());
        assertThat(visibility.load(old,scope,old.rankedAssetIds()).assets()).containsOnlyKeys(1L);
        assertThat(visibility.load(old,scope,old.rankedAssetIds()).assets()).isEmpty();
        verify(lookup,times(2)).liveSources(Set.of(3L));
    }

    @Test void pausedAndUnavailableSourcesStayVisible() {
        var old = session(device(1,9,3),device(2,9,3),device(3,9,8));
        when(lookup.liveSources(Set.of(3L,8L))).thenReturn(Set.of(3L,8L));
        assertThat(visibility.load(old,scope,old.rankedAssetIds()).assets()).hasSize(3);
        verify(lookup,only()).liveSources(Set.of(3L,8L));
    }

    @Test void cloudAssetsNeverQueryLookup() {
        var cloud = new Asset(1,AssetKind.IMAGE,AssetOrigin.CLOUD,9,4L,41L,null,null,null,Instant.EPOCH,
                80,60,AssetStatus.READY,null,0,Instant.EPOCH,null,null,null);
        var pdf = new Asset(2,AssetKind.PDF,AssetOrigin.CLOUD,9,4L,null,null,null,null,Instant.EPOCH,
                null,null,AssetStatus.READY,null,0,Instant.EPOCH,null,null,42L);
        var pic = new Picture();
        pic.setId(41L);
        pic.setSpaceId(4L);
        var doc = new Document();
        doc.setId(42L);
        doc.setSpaceId(4L);
        when(pictures.selectByIds(List.of(41L))).thenReturn(List.of(pic));
        when(documents.selectByIds(List.of(42L))).thenReturn(List.of(doc));
        var s = session(cloud,pdf);
        assertThat(visibility.load(s,scope,s.rankedAssetIds()).assets()).containsOnlyKeys(1L,2L);
        verifyNoInteractions(lookup);
    }

    @Test void threeArgConstructorKeepsOldBehavior() {
        var s = session(device(1,9,3));
        assertThat(new RecallVisibility(assets,pictures,documents).load(s,scope,s.rankedAssetIds()).assets())
                .containsOnlyKeys(1L);
    }
}
