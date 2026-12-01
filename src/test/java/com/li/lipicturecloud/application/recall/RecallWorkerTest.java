package com.li.lipicturecloud.application.recall;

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
    final RecallWorker worker = new RecallWorker(assets,service,index,Clock.systemUTC(),2,scheduler,pool);

    @Test void onlySuccessfulClaimsConsumeSlotsAndKeepTheirToken() {
        when(assets.findDue(any(),eq(2))).thenReturn(List.of(1L,2L));
        when(assets.claim(eq(1L),anyString(),any(),any())).thenReturn(true);
        List<Runnable> queued = new ArrayList<>();
        doAnswer(call -> queued.add(call.getArgument(0))).when(pool).execute(any());
        worker.tick();
        assertThat(queued).hasSize(1);
        var token = org.mockito.ArgumentCaptor.forClass(String.class);
        var order = inOrder(assets);
        order.verify(assets).releaseExpiredLeases(any());
        order.verify(assets).findDue(any(),eq(2));
        order.verify(assets).claim(eq(1L),token.capture(),any(),any());
        queued.getFirst().run();
        verify(service).process(1,token.getValue());
    }

    @Test void occupiedSlotsPreventMoreClaims() {
        when(assets.findDue(any(),eq(2))).thenReturn(List.of(1L,2L));
        when(assets.claim(anyLong(),anyString(),any(),any())).thenReturn(true);
        worker.tick(); worker.tick();
        verify(assets,times(1)).findDue(any(),anyInt());
    }

    @Test void failedIndexDeletePreservesMysqlForNextTick() {
        when(assets.findDeleting(20)).thenReturn(List.of(1L,2L));
        doThrow(new RuntimeException()).when(index).removeByAsset(1L);
        worker.tick();
        verify(assets,never()).deleteIfDeleting(1L);
        var order = inOrder(index,assets);
        order.verify(index).removeByAsset(2L); order.verify(assets).deleteIfDeleting(2L);
    }

    @Test void nudgeSchedulesImmediateTick() {
        worker.start(); worker.nudge(); verify(scheduler).execute(any());
    }
}
