package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.domain.airuntime.*;
import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.infrastructure.document.PdfPageReader;
import com.li.lipicturecloud.infrastructure.document.TestPdfs;
import com.li.lipicturecloud.infrastructure.recall.InMemoryRecallIndex;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Path;
import java.time.*;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class DocumentUnderstandingServiceTest {
    static final Instant NOW = Instant.parse("2030-01-01T09:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW,ZoneOffset.UTC);
    static final Understanding U = new Understanding("错误", "IDE", "红色", "截图", List.of("数据库"));
    static final float[] VECTOR = {1,0};
    static final UnderstandingModel.Result RESULT = new UnderstandingModel.Result(U,"flash","v1",21,9);
    @Autowired AssetRepository assets;
    final ModelUsageService usage = mock(ModelUsageService.class);
    final InMemoryRecallIndex index = spy(new InMemoryRecallIndex());
    final UnderstandingModel model = mock(UnderstandingModel.class);
    DocumentPages pages = (asset,sink) -> sink.accept(text(1,LONG)) && sink.accept(scan(2)) && sink.accept(text(3,"紫藤折纸调度法"));
    final RecallEmbedder embedder = mock(RecallEmbedder.class);
    final RecallQuota quota = mock(RecallQuota.class);
    final DocumentUnderstandingService.Sleeper sleeper = mock(DocumentUnderstandingService.Sleeper.class);
    DocumentUnderstandingService service;
    static final String LONG = "第一页正文".repeat(20);
    static final RecallScope SCOPE = new RecallScope(99,List.of(5L));
    long id;


    static PdfPageReader.Page text(int n, String text) { return new PdfPageReader.Page(n,text,null); }
    static PdfPageReader.Page scan(int n) { return new PdfPageReader.Page(n,"",new byte[]{1}); }
    Asset state() { return assets.findById(id).orElseThrow(); }
    List<RecallHit> hits() { return index.search(SCOPE,VECTOR,Set.of(),20); }

    @BeforeEach void setUp() {
        id = assets.createDocumentPending(7,5,99,"开题报告.pdf",NOW);
        assertThat(assets.claim(id,"t1",NOW,NOW.plusSeconds(300))).isTrue();
        when(model.understandPdfPage(any())).thenReturn(RESULT);
        when(embedder.embedAll(any())).thenAnswer(c -> java.util.Collections.nCopies(((List<?>)c.getArgument(0)).size(),VECTOR));
        when(quota.tryAcquire(RecallQuota.Kind.UNDERSTAND,99)).thenReturn(true);
        service = new DocumentUnderstandingService(assets,(asset,sink) -> pages.read(asset,sink),
                model,embedder,index,quota,usage,CLOCK,"flash",sleeper);
    }
    @Test void textPagesSkipModelScannedPagesUseItAndEveryPageIsSearchable() {
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.READY);
        verify(model, times(1)).understandPdfPage(any());                         // 只有扫描页调模型
        verify(quota, times(1)).tryAcquire(RecallQuota.Kind.UNDERSTAND, 99);
        assertThat(assets.findSegment(id, 3).orElseThrow().understanding().text()).contains("紫藤折纸调度法");
        assertThat(assets.findSegment(id, 2).orElseThrow().model()).isEqualTo("flash");
        assertThat(assets.findSegment(id, 1).orElseThrow().promptVersion()).isEqualTo(DocumentUnderstandingService.TEXT_PROMPT_VERSION);
        assertThat(hits()).extracting(RecallHit::assetId).containsOnly(id).hasSize(3);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void undecodablePageIsNotChargedOrIndexedAndDoesNotRenumberFollowingPages(
            @TempDir Path dir, CapturedOutput output) throws Exception {
        Path file = TestPdfs.unreadableMiddlePage(dir);
        var reader = new PdfPageReader(PdfPageReader.Limits.defaults());
        pages = (asset, sink) -> reader.read(file, sink);

        service.process(id, "t1");

        assertThat(state().status()).isEqualTo(AssetStatus.READY);
        verify(model, times(2)).understandPdfPage(any());
        verify(quota, times(2)).tryAcquire(RecallQuota.Kind.UNDERSTAND, 99);
        assertThat(assets.findSegment(id, 1)).isPresent();
        assertThat(assets.findSegment(id, 2)).isEmpty();
        assertThat(assets.findSegment(id, 3)).isPresent();
        assertThat(hits()).hasSize(2);
        assertThat(output.getAll()).contains("pdf_page_unreadable assetId=" + id + " page=2 error=IOException",
                "pdf_processed assetId=" + id + " pages=3 rendered=2 rejected=0 unreadable=1", "heapMaxMb=")
                .doesNotContain("FooDecode");
    }

    @Test void onlyUndecodablePageFailsWithoutAnyModelOrQuotaUse(@TempDir Path dir) throws Exception {
        Path file = TestPdfs.unreadableImage(dir);
        var reader = new PdfPageReader(PdfPageReader.Limits.defaults());
        pages = (asset, sink) -> reader.read(file, sink);

        service.process(id, "t1");

        assertThat(state().status()).isEqualTo(AssetStatus.FAILED);
        assertThat(state().failCode()).isEqualTo("UNREADABLE_IMAGE");
        assertThat(assets.findSegment(id, 1)).isEmpty();
        verifyNoInteractions(model, quota, embedder, index, usage);
    }

    @Test void unreadablePageTakesPrecedenceOverNoContentWhenTheRemainingScanIsRejected() {
        pages = (asset, sink) -> sink.accept(new PdfPageReader.Page(1, "", null, true)) && sink.accept(scan(2));
        when(model.understandPdfPage(any())).thenThrow(new IllegalStateException("rejected"));

        service.process(id, "t1");

        assertThat(state().status()).isEqualTo(AssetStatus.FAILED);
        assertThat(state().failCode()).isEqualTo("UNREADABLE_IMAGE");
        verify(model).understandPdfPage(any());
        verify(quota).tryAcquire(RecallQuota.Kind.UNDERSTAND, 99);
        verifyNoInteractions(embedder, index);
    }

    @Test void describeCarriesFileNameAndPageNumber() {
        service.process(id, "t1");
        verify(embedder).embedAll(argThat(texts -> texts.size() == 6 && texts.get(4).startsWith("PDF 文档《开题报告.pdf》第 3 页")));
    }

    @Test void leaseIsExtendedPerPageAndLostLeaseWritesNothing() {
        pages = (asset, sink) -> { assets.markDeletingByDocument(7); return sink.accept(text(1, LONG)); };
        service.process(id, "t1");
        assertThat(assets.findSegment(id, 1)).isEmpty();
        verifyNoInteractions(embedder);
        assertThat(index.search(SCOPE, VECTOR, Set.of(), 20)).isEmpty();
    }

    @Test void rejectedScanPageIsSkippedOthersKept() {
        when(model.understandPdfPage(any())).thenThrow(new IllegalStateException("rejected"));
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.READY);
        assertThat(assets.findSegment(id, 2)).isEmpty();
        assertThat(assets.findSegment(id, 1)).isPresent();
    }


    @Test void allRejectedFailsWithNoContent() {
        pages=(asset,sink)->sink.accept(scan(1));
        when(model.understandPdfPage(any())).thenThrow(new IllegalStateException());
        service.process(id,"t1");
        assertThat(state().status()).isEqualTo(AssetStatus.FAILED);
        assertThat(state().failCode()).isEqualTo("NO_CONTENT");
    }
    @Test void pageRetryRecoversTransientFailureWithoutRechargingQuota() throws InterruptedException {
        when(model.understandPdfPage(any())).thenThrow(new UnderstandingModel.RetryableException("MODEL_UNAVAILABLE"))
                .thenReturn(RESULT);
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.READY);
        verify(quota).tryAcquire(RecallQuota.Kind.UNDERSTAND, 99);
        verify(model, times(2)).understandPdfPage(any());
        verify(sleeper).sleep(Duration.ofSeconds(2));
        verify(usage).recordFailure(99L, ModelTask.RECALL_UNDERSTANDING, null, ModelProvider.DASHSCOPE,
                "flash", CostSource.PLATFORM, "MODEL_UNAVAILABLE");
    }

    @Test void rateLimitedWaitsLonger() throws InterruptedException {
        var limited = new UnderstandingModel.RetryableException("RATE_LIMITED");
        when(model.understandPdfPage(any())).thenThrow(limited).thenThrow(limited).thenReturn(RESULT);
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.READY);
        verify(sleeper, times(2)).sleep(Duration.ofSeconds(10));
    }

    @Test void lostLeaseWhileWaitingStopsBeforeAnotherCall() throws InterruptedException {
        when(model.understandPdfPage(any())).thenThrow(new UnderstandingModel.RetryableException("MODEL_UNAVAILABLE"));
        doAnswer(call -> { assets.markDeletingByDocument(7); return null; }).when(sleeper).sleep(any());
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.DELETING);
        verify(model).understandPdfPage(any());
        verifyNoInteractions(embedder);
        assertThat(assets.findSegment(id, 1)).isEmpty();
    }

    @Test void pageFailingThreeTimesFallsBackToDocumentRetry() throws InterruptedException {
        when(model.understandPdfPage(any())).thenThrow(new UnderstandingModel.RetryableException("MODEL_5XX"))
                .thenThrow(new UnderstandingModel.RetryableException("PARSE_ERROR"))
                .thenThrow(new UnderstandingModel.RetryableException("MODEL_UNAVAILABLE"));
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.PENDING);
        assertThat(state().nextAttemptAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(state().failCode()).isEqualTo("MODEL_UNAVAILABLE");
        assertThat(assets.findSegment(id, 1)).isEmpty();
        verify(model, times(3)).understandPdfPage(any());
        verify(usage, times(3)).recordFailure(eq(99L), eq(ModelTask.RECALL_UNDERSTANDING), isNull(),
                eq(ModelProvider.DASHSCOPE), eq("flash"), eq(CostSource.PLATFORM), anyString());
        var waits = inOrder(sleeper);
        waits.verify(sleeper).sleep(Duration.ofSeconds(2));
        waits.verify(sleeper).sleep(Duration.ofSeconds(6));
    }

    @Test void retryableModelErrorRetriesWholeDocument() {
        when(model.understandPdfPage(any())).thenThrow(new UnderstandingModel.RetryableException("MODEL_5XX"));
        service.process(id,"t1");
        assertThat(state().status()).isEqualTo(AssetStatus.PENDING);
        assertThat(state().failCode()).isEqualTo("MODEL_5XX");
        assertThat(assets.findSegment(id,1)).isEmpty();
    }
    @Test void quotaExhaustedPostponesToNextDay() {
        when(quota.tryAcquire(any(),anyLong())).thenReturn(false);
        service.process(id,"t1");
        assertThat(state().status()).isEqualTo(AssetStatus.PENDING);
        assertThat(state().nextAttemptAt()).isEqualTo(Instant.parse("2030-01-01T16:05:00Z"));
        verifyNoInteractions(model);
    }
    @Test void vectorReadFailureRetriesOnlyTheAffectedBatchWithoutRepeatingOcr() {
        pages = (asset, sink) -> {
            for (int page = 1; page <= 11; page++) if (!sink.accept(scan(page))) return false;
            return true;
        };
        var starts = new java.util.ArrayList<Integer>();
        var sizes = new java.util.ArrayList<Integer>();
        var failed = new java.util.concurrent.atomic.AtomicBoolean();
        doAnswer(call -> {
            List<String> texts = call.getArgument(0);
            int page = Integer.parseInt(texts.getFirst().split("第 ")[1].split(" 页")[0]);
            starts.add(page);
            sizes.add(texts.size());
            if (texts.size() > 10 || (page == 6 && !failed.getAndSet(true))) throw closedVectorResponse();
            return java.util.Collections.nCopies(texts.size(), VECTOR);
        }).when(embedder).embedAll(anyList());

        service.process(id, "t1");

        assertThat(state().status()).isEqualTo(AssetStatus.READY);
        assertThat(starts).containsExactly(1, 6, 6, 11);
        assertThat(sizes).containsExactly(10, 10, 10, 2);
        assertThat(index.documentPageScores(SCOPE, VECTOR, Set.of(), Set.of(id))).hasSize(11);
        verify(model, times(11)).understandPdfPage(any());
        verify(quota, times(11)).tryAcquire(RecallQuota.Kind.UNDERSTAND, 99);
    }

    private static RuntimeException closedVectorResponse() {
        return new org.springframework.web.client.RestClientException("read failed", new java.io.IOException("closed"));
    }

    @Test void exhaustedVectorBatchFailsWithoutSchedulingOcrAgain() throws InterruptedException {
        doThrow(closedVectorResponse()).when(embedder).embedAll(anyList());
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.FAILED);
        assertThat(state().failCode()).isEqualTo("INDEX_ERROR");
        assertThat(assets.findSegment(id, 1)).isEmpty();
        verify(embedder, times(5)).embedAll(anyList());
        verify(model).understandPdfPage(any());
        var waits = inOrder(sleeper);
        waits.verify(sleeper).sleep(Duration.ofSeconds(2));
        waits.verify(sleeper).sleep(Duration.ofSeconds(6));
        waits.verify(sleeper, times(2)).sleep(Duration.ofSeconds(10));
    }

    @Test void lostLeaseDuringVectorRetryPreventsAnotherRequest() throws InterruptedException {
        doThrow(closedVectorResponse()).when(embedder).embedAll(anyList());
        doAnswer(call -> { assets.markDeletingByDocument(7); return null; }).when(sleeper).sleep(any());
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.DELETING);
        verify(embedder).embedAll(anyList());
        verify(index, never()).upsert(anyList());
        assertThat(assets.findSegment(id, 1)).isEmpty();
    }

    @Test void rateLimitedVectorBatchWaitsTenSeconds() throws InterruptedException {
        var limited = new org.springframework.web.client.HttpClientErrorException(
                org.springframework.http.HttpStatus.TOO_MANY_REQUESTS);
        doThrow(limited).doAnswer(call -> java.util.Collections.nCopies(
                ((List<?>) call.getArgument(0)).size(), VECTOR)).when(embedder).embedAll(anyList());
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.READY);
        verify(sleeper).sleep(Duration.ofSeconds(10));
    }

    @Test void rejectedVectorRequestDoesNotRetryTheBatch() {
        doThrow(new org.springframework.web.client.HttpClientErrorException(org.springframework.http.HttpStatus.BAD_REQUEST))
                .when(embedder).embedAll(anyList());
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.FAILED);
        assertThat(state().failCode()).isEqualTo("INDEX_ERROR");
        verify(embedder).embedAll(anyList());
        verifyNoInteractions(sleeper);
    }

    @Test void malformedVectorPayloadDoesNotRetryTheBatch() {
        doThrow(new IllegalStateException("malformed embedding response")).when(embedder).embedAll(anyList());
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.FAILED);
        assertThat(state().failCode()).isEqualTo("INDEX_ERROR");
        verify(embedder).embedAll(anyList());
        verifyNoInteractions(sleeper);
    }

    @Test void invalidPdfFailsImmediately() {
        pages=(asset,sink)->{throw new PdfPageReader.InvalidPdfException("TOO_MANY_PAGES");};
        service.process(id,"t1");
        assertThat(state().status()).isEqualTo(AssetStatus.FAILED);
        assertThat(state().failCode()).isEqualTo("TOO_MANY_PAGES");
    }
    @Test void goneDocumentMarksAssetDeleting() {
        pages=(asset,sink)->{throw new RecallImageSource.GoneException();};
        service.process(id,"t1");
        assertThat(state().status()).isEqualTo(AssetStatus.DELETING);
    }
    @Test void ignoresImageAssets() {
        long image=assets.upsertCloudPending(77,5,99,NOW,1,1).assetId();
        assets.claim(image,"i",NOW,NOW.plusSeconds(300));
        service.process(image,"i");
        assertThat(assets.findById(image).orElseThrow().status()).isEqualTo(AssetStatus.PROCESSING);
        verifyNoInteractions(model,embedder);
    }

    @Test void waitingForQuotaDoesNotConsumeAnErrorRetry() {
        when(quota.tryAcquire(any(),anyLong())).thenReturn(false,false,true);
        for (String token : List.of("t1","t2")) {
            service.process(id,token);
            Instant next=state().nextAttemptAt();
            assets.claim(id,token.equals("t1")?"t2":"t3",next,next.plusSeconds(300));
        }
        when(model.understandPdfPage(any())).thenThrow(new UnderstandingModel.RetryableException("MODEL_5XX"));
        service.process(id,"t3");
        assertThat(state().status()).isEqualTo(AssetStatus.PENDING);
        assertThat(state().nextAttemptAt()).isEqualTo(NOW.plusSeconds(60));
    }

    @Test void blankModelResponseConsumesQuotaButProducesNoSegment() {
        pages=(asset,sink)->sink.accept(scan(1));
        when(model.understandPdfPage(any())).thenReturn(new UnderstandingModel.Result(
                new Understanding("","","","",List.of()),"flash","full-v2",10,5));
        service.process(id,"t1");
        assertThat(state().failCode()).isEqualTo("NO_CONTENT");
        assertThat(assets.findSegment(id,1)).isEmpty();
        verify(quota).tryAcquire(RecallQuota.Kind.UNDERSTAND,99);
    }
}
