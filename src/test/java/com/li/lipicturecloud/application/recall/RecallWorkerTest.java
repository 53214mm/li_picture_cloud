package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.AssetKind;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecallWorkerTest {
    final AssetRepository assets = mock(AssetRepository.class);
    final AssetUnderstandingService service = mock(AssetUnderstandingService.class);
    final RecallIndex index = mock(RecallIndex.class);
    final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
    final ExecutorService pool = mock(ExecutorService.class);
    final DocumentUnderstandingService documents = mock(DocumentUnderstandingService.class);
    final RecallWorker worker = new RecallWorker(assets,service,documents,index,Clock.systemUTC(),2,scheduler,pool);

    @Test void onlySuccessfulClaimsConsumeSlotsAndKeepTheirToken() {
        when(assets.findDue(any(),eq(2),eq(AssetKind.IMAGE))).thenReturn(List.of(1L,2L));
        when(assets.claim(eq(1L),anyString(),any(),any())).thenReturn(true);
        List<Runnable> queued = new ArrayList<>();
        doAnswer(call -> queued.add(call.getArgument(0))).when(pool).execute(any());
        worker.tick();
        assertThat(queued).hasSize(1);
        var token = org.mockito.ArgumentCaptor.forClass(String.class);
        var order = inOrder(assets);
        order.verify(assets).releaseExpiredLeases(any());
        order.verify(assets).findDue(any(),eq(2),eq(AssetKind.IMAGE));
        order.verify(assets).claim(eq(1L),token.capture(),any(),any());
        queued.getFirst().run();
        verify(service).process(1,token.getValue());
    }

    @Test void occupiedSlotsPreventMoreClaims() {
        when(assets.findDue(any(),eq(2),eq(AssetKind.IMAGE))).thenReturn(List.of(1L,2L));
        when(assets.claim(anyLong(),anyString(),any(),any())).thenReturn(true);
        worker.tick(); worker.tick();
        verify(assets,times(1)).findDue(any(),anyInt(),eq(AssetKind.IMAGE));
    }

    @Test void failedIndexDeletePreservesMysqlForNextTick() {
        when(assets.findDeleting(20)).thenReturn(List.of(1L,2L));
        doAnswer(call -> { call.getArgument(1,Runnable.class).run(); return true; })
                .when(assets).deleteIfDeleting(anyLong(),any(Runnable.class));
        doThrow(new RuntimeException()).when(index).removeByAsset(1L);
        worker.tick();
        verify(index).removeByAsset(1L);
        verify(index).removeByAsset(2L);
    }

    @Test void nudgeSchedulesImmediateTick() {
        worker.start(); worker.nudge(); verify(scheduler).execute(any());
    }

    @Test void staleDeletingScanCannotEraseReactivatedAsset() {
        when(assets.findDeleting(20)).thenReturn(List.of(1L));
        when(assets.deleteIfDeleting(eq(1L),any(Runnable.class))).thenReturn(false);
        worker.tick();
        verify(index,never()).removeByAsset(1L);
    }

    @Test void atMostOnePdfRunsAndItDoesNotBlockImages() {
        when(assets.findDue(any(),anyInt(),eq(AssetKind.PDF))).thenReturn(List.of(10L,11L));
        when(assets.findDue(any(),anyInt(),eq(AssetKind.IMAGE))).thenReturn(List.of(20L));
        when(assets.claim(anyLong(),anyString(),any(),any())).thenReturn(true);
        List<Runnable> queued = new ArrayList<>();
        doAnswer(c -> queued.add(c.getArgument(0))).when(pool).execute(any());
        worker.tick();
        worker.tick();
        assertThat(queued).hasSize(2);
        verify(assets,never()).claim(eq(11L),anyString(),any(),any());
        queued.forEach(Runnable::run);
        verify(documents).process(eq(10L),anyString());
        verify(service).process(eq(20L),anyString());
    }
}
