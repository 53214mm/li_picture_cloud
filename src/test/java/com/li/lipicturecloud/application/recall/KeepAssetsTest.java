package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.mapper.DocumentMapper;
import com.li.lipicturecloud.mapper.PictureMapper;
import com.li.lipicturecloud.model.entity.Picture;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class KeepAssetsTest {
    final AssetRepository assets = mock(AssetRepository.class);
    final PictureMapper pictures = mock(PictureMapper.class);
    final DeviceSourceLookup.Detailed sources = mock(DeviceSourceLookup.Detailed.class);
    final KeepAssets keeps = new KeepAssets(assets, user -> new RecallScope(user, List.of(4L)),
            new RecallVisibility(assets, pictures, mock(DocumentMapper.class), sources));

    private void seed(AssetKind kind, boolean device, long space) {
        var a = new Asset(1, kind, device ? AssetOrigin.DEVICE : AssetOrigin.CLOUD, 9,
                device ? null : space, device ? null : 3L, device ? 5L : null, null, null, Instant.EPOCH,
                2, 2, AssetStatus.READY, null, 0, Instant.EPOCH, null, null, null);
        when(assets.findByIds(anyCollection())).thenReturn(List.of(a));
        when(assets.firstSegmentIds(anyCollection())).thenReturn(Map.of(1L,11L));
        when(assets.existingReadySegments(anyCollection())).thenReturn(Set.of(11L));
        var p = new Picture();
        p.setId(3L);
        p.setSpaceId(space);
        when(pictures.selectByIds(anyCollection())).thenReturn(List.of(p));
    }

    @Test void deviceImageOfRevokedSourceHidden() {
        seed(AssetKind.IMAGE, true, 0);
        assertThat(keeps.readySegments(9, List.of(1L))).isEmpty();
        verify(sources).describe(9, Set.of(5L));
    }

    @Test void cloudImageOutsideSpaceHidden() {
        seed(AssetKind.IMAGE, false, 6);
        assertThat(keeps.readySegments(9, List.of(1L))).isEmpty();
    }

    @Test void pdfExcluded() {
        for (var kind : List.of(AssetKind.PDF, AssetKind.TEXT)) {
            seed(kind, false, 4);
            assertThat(keeps.readySegments(9, List.of(1L))).isEmpty();
        }
    }

    @Test void pausedSourceStillVisible() {
        seed(AssetKind.IMAGE, true, 0);
        when(sources.describe(9,Set.of(5L))).thenReturn(Map.of(5L,new DeviceSourceView(5,3,"demo","PAUSED")));
        assertThat(keeps.readySegments(9, List.of(1L))).containsExactly(entry(1L,11L));
        assertThat(keeps.readySegments(8, List.of(1L))).isEmpty();
    }

    @Test void missingFirstSegmentCannotBecomeVisible() {
        seed(AssetKind.IMAGE, false, 4);
        when(assets.firstSegmentIds(anyCollection())).thenReturn(Map.of());
        assertThat(keeps.readySegments(9, List.of(1L))).isEmpty();
    }

    @Test void missingSegmentDoesNotHideAnotherVisibleImage() {
        seed(AssetKind.IMAGE, false, 4);
        var current = assets.findByIds(List.of(1L)).getFirst();
        var missing = new Asset(2, AssetKind.IMAGE, AssetOrigin.CLOUD, 9, 4L, 6L, null, null, null,
                Instant.EPOCH, 2, 2, AssetStatus.READY, null, 0, Instant.EPOCH, null, null, null);
        when(assets.findByIds(List.of(2L,1L))).thenReturn(List.of(missing,current));
        var view = keeps.view(9, List.of(2L,1L));
        assertThat(view.segments()).containsExactly(entry(1L,11L));
        assertThat(view.visible().assets()).containsOnlyKeys(1L);
        verify(assets).firstSegmentIds(List.of(2L,1L));
        verify(assets, never()).findSegment(anyLong(),anyInt());
    }

    @Test void returnsCurrentSegment() {
        seed(AssetKind.IMAGE, false, 4);
        var view = keeps.view(9, List.of(1L,1L));
        assertThat(view.segments()).containsExactly(entry(1L,11L));
        assertThat(view.visible().pictures()).containsOnlyKeys(3L);
        when(assets.existingReadySegments(anyCollection())).thenReturn(Set.of());
        assertThat(keeps.readySegments(9, List.of(1L))).isEmpty();
    }

    @Test void emptyBatchDoesNotCallSegmentMapper() {
        var mapper = mock(com.li.lipicturecloud.mapper.AssetSegmentMapper.class);
        var repo = new com.li.lipicturecloud.infrastructure.persistence.recall.MybatisAssetRepository(
                null, mapper, null, null);
        assertThat(repo.firstSegmentIds(List.of())).isEmpty();
        verifyNoInteractions(mapper);
    }
}
