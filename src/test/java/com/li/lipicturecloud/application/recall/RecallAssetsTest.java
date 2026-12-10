package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.AssetRepository;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class RecallAssetsTest {
    final AssetRepository assets = mock(AssetRepository.class);
    final RecallIndex index = mock(RecallIndex.class);
    final RecallWorker worker = mock(RecallWorker.class);
    final DefaultRecallAssets hooks = new DefaultRecallAssets(assets,index,worker,Clock.systemUTC());
    final Instant now=Instant.EPOCH;
    final TransactionTemplate tx=new TransactionTemplate(new DataSourceTransactionManager(
            new DriverManagerDataSource("jdbc:h2:mem:recall_hook_tx","sa","")));

    @Test void publicPictureDoesNotRegister() {
        hooks.pictureStored(1,null,2,now,16,9,false);
        verifyNoInteractions(assets,index,worker);
    }

    @Test void commitDeletesOnlyReplacedSegmentsAndWakesWorker() {
        when(assets.upsertCloudPending(1,5,2,now,16,9)).thenReturn(new AssetRepository.CloudUpsert(4,false,List.of(7L)));
        tx.executeWithoutResult(s -> {
            hooks.pictureStored(1,5L,2,now,16,9,true);
            verifyNoInteractions(index,worker);
        });
        verify(index).removeSegments(List.of(7L));
        verify(worker).nudge();
    }

    @Test void rollbackDoesNotWakeWorkerOrTouchPg() {
        when(assets.upsertCloudPending(1,5,2,now,16,9)).thenReturn(new AssetRepository.CloudUpsert(4,false,List.of(7L)));
        tx.executeWithoutResult(s -> { hooks.pictureStored(1,5L,2,now,16,9,true); s.setRollbackOnly(); });
        verifyNoInteractions(index,worker);
    }

    @Test void manualRetryOnlyWakesForActualReset() {
        var a=mock(com.li.lipicturecloud.domain.recall.Asset.class);
        when(a.id()).thenReturn(7L);
        when(assets.findByPictureId(1)).thenReturn(java.util.Optional.of(a));
        when(assets.resetFailed(eq(7L),any())).thenReturn(false,true);
        assertThat(hooks.retry(1)).isFalse(); verifyNoInteractions(worker);
        assertThat(hooks.retry(1)).isTrue(); verify(worker).nudge();
    }

    @Test void documentHooksTrackCreationRemovalAndStatus() {
        tx.executeWithoutResult(s -> {
            hooks.documentStored(7, 5, 99, "a.pdf", now);
            verifyNoInteractions(worker);
        });
        verify(assets).createDocumentPending(7, 5, 99, "a.pdf", now);
        verify(worker).nudge();
        when(assets.statusByDocumentIds(List.of(7L))).thenReturn(java.util.Map.of(7L,
                com.li.lipicturecloud.domain.recall.AssetStatus.PENDING));
        assertThat(hooks.statusByDocumentIds(List.of(7L))).containsEntry(7L, "PROCESSING");
        var asset = mock(com.li.lipicturecloud.domain.recall.Asset.class);
        when(asset.id()).thenReturn(23L);
        when(assets.findByDocumentId(7)).thenReturn(java.util.Optional.of(asset));
        when(assets.resetFailed(eq(23L),any())).thenReturn(false,true);
        assertThat(hooks.retryDocument(7)).isFalse();
        assertThat(hooks.retryDocument(7)).isTrue();
        hooks.documentRemoved(7);
        verify(assets).markDeletingByDocument(7);
    }
}
