package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.domain.airuntime.*;
import com.li.lipicturecloud.domain.recall.*;
import com.li.lipicturecloud.infrastructure.recall.InMemoryRecallIndex;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import com.li.lipicturecloud.infrastructure.document.PdfPageReader;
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
        when(model.understand(any())).thenReturn(RESULT);
        when(embedder.embedAll(any())).thenAnswer(c -> java.util.Collections.nCopies(((List<?>)c.getArgument(0)).size(),VECTOR));
        when(quota.tryAcquire(RecallQuota.Kind.UNDERSTAND,99)).thenReturn(true);
        service = new DocumentUnderstandingService(assets,(asset,sink) -> pages.read(asset,sink),
                model,embedder,index,quota,usage,CLOCK,"flash");
    }
    @Test void textPagesSkipModelScannedPagesUseItAndEveryPageIsSearchable() {
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.READY);
        verify(model, times(1)).understand(any());                         // 只有扫描页调模型
        verify(quota, times(1)).tryAcquire(RecallQuota.Kind.UNDERSTAND, 99);
        assertThat(assets.findSegment(id, 3).orElseThrow().understanding().text()).contains("紫藤折纸调度法");
        assertThat(assets.findSegment(id, 2).orElseThrow().model()).isEqualTo("flash");
        assertThat(assets.findSegment(id, 1).orElseThrow().promptVersion()).isEqualTo(DocumentUnderstandingService.TEXT_PROMPT_VERSION);
        assertThat(hits()).extracting(RecallHit::assetId).containsOnly(id).hasSize(3);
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
        when(model.understand(any())).thenThrow(new IllegalStateException("rejected"));
        service.process(id, "t1");
        assertThat(state().status()).isEqualTo(AssetStatus.READY);
        assertThat(assets.findSegment(id, 2)).isEmpty();
        assertThat(assets.findSegment(id, 1)).isPresent();
    }


    @Test void allRejectedFailsWithNoContent() {
        pages=(asset,sink)->sink.accept(scan(1));
        when(model.understand(any())).thenThrow(new IllegalStateException());
        service.process(id,"t1");
        assertThat(state().status()).isEqualTo(AssetStatus.FAILED);
        assertThat(state().failCode()).isEqualTo("NO_CONTENT");
    }
    @Test void retryableModelErrorRetriesWholeDocument() {
        when(model.understand(any())).thenThrow(new UnderstandingModel.RetryableException("MODEL_5XX"));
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
        when(model.understand(any())).thenThrow(new UnderstandingModel.RetryableException("MODEL_5XX"));
        service.process(id,"t3");
        assertThat(state().status()).isEqualTo(AssetStatus.PENDING);
        assertThat(state().nextAttemptAt()).isEqualTo(NOW.plusSeconds(60));
    }

    @Test void blankModelResponseConsumesQuotaButProducesNoSegment() {
        pages=(asset,sink)->sink.accept(scan(1));
        when(model.understand(any())).thenReturn(new UnderstandingModel.Result(
                new Understanding("","","","",List.of()),"flash","full-v2",10,5));
        service.process(id,"t1");
        assertThat(state().failCode()).isEqualTo("NO_CONTENT");
        assertThat(assets.findSegment(id,1)).isEmpty();
        verify(quota).tryAcquire(RecallQuota.Kind.UNDERSTAND,99);
    }
}
