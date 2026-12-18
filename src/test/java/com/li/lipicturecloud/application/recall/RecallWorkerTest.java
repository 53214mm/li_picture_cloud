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

    final TextDocumentIndexService texts = mock(TextDocumentIndexService.class);
    final RecallWorker both = new RecallWorker(assets, service, documents, texts, index, Clock.systemUTC(), 2, scheduler, pool);
    final List<Runnable> queued = new ArrayList<>();

    /** 跑一轮：tick 后把派出的任务执行完，文档通道随之空出。 */
    void round() {
        queued.clear();
        both.tick();
        queued.forEach(Runnable::run);
    }

    void queues(List<Long> pdfIds, List<Long> textIds) {
        when(assets.findDue(any(), eq(1), eq(AssetKind.PDF))).thenReturn(pdfIds);
        when(assets.findDue(any(), eq(1), eq(AssetKind.TEXT))).thenReturn(textIds);
        doAnswer(c -> queued.add(c.getArgument(0))).when(pool).execute(any());
    }

    @Test void pdfAndTextTakeTurnsWhenBothKeepArriving() {
        queues(List.of(10L), List.of(30L));
        when(assets.claim(anyLong(), anyString(), any(), any())).thenReturn(true);
        var order = inOrder(documents, texts);
        for (int i = 0; i < 2; i++) {
            round();
            round();
        }
        order.verify(documents).process(eq(10L), anyString());
        order.verify(texts).process(eq(30L), anyString());
        order.verify(documents).process(eq(10L), anyString());
        order.verify(texts).process(eq(30L), anyString());
    }

    @Test void onlyOneKindWaitingKeepsTheLaneBusyWithIt() {
        queues(List.of(), List.of(30L));
        when(assets.claim(anyLong(), anyString(), any(), any())).thenReturn(true);
        round(); round(); round();
        verify(texts, times(3)).process(eq(30L), anyString());
        verifyNoInteractions(documents);
    }

    @Test void documentLaneHoldsOneAtATimeAndImagesStillFlow() {
        queues(List.of(10L), List.of(30L));
        when(assets.findDue(any(), eq(1), eq(AssetKind.IMAGE))).thenReturn(List.of(1L));
        when(assets.claim(anyLong(), anyString(), any(), any())).thenReturn(true);
        doAnswer(c -> queued.add(c.getArgument(0))).when(pool).execute(any());
        both.tick();                                         // 文档通道领 1 份，剩下 1 个位置给图片
        both.tick();                                         // 位置已满，不再领
        verify(assets, times(1)).claim(eq(10L), anyString(), any(), any());
        verify(assets, never()).claim(eq(30L), anyString(), any(), any());
        verify(assets, times(1)).claim(eq(1L), anyString(), any(), any());
    }

    @Test void lostClaimFallsBackToTheOtherKindWithoutExtraAttempts() {
        queues(List.of(10L), List.of(30L));
        when(assets.claim(eq(10L), anyString(), any(), any())).thenReturn(false);    // PDF 被另一实例抢走
        when(assets.claim(eq(30L), anyString(), any(), any())).thenReturn(true);
        round();
        verify(texts).process(eq(30L), anyString());
        verify(assets, times(1)).claim(eq(10L), anyString(), any(), any());           // 每份只领一次，attempts 只在领到时加 1
        verify(assets, times(1)).claim(eq(30L), anyString(), any(), any());
    }
}
