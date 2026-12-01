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

import java.time.*;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class AssetUnderstandingServiceTest {
    static final Instant NOW = Instant.parse("2030-01-01T09:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW,ZoneOffset.UTC);
    static final Understanding U = new Understanding("错误", "IDE", "红色", "截图", List.of("数据库"));
    static final float[] VECTOR = {1,0};
    static final UnderstandingModel.Result RESULT = new UnderstandingModel.Result(U,"flash","v1",21,9);
    @Autowired AssetRepository assets;
    final ModelUsageService usage = mock(ModelUsageService.class);
    final InMemoryRecallIndex index = spy(new InMemoryRecallIndex());
    final UnderstandingModel model = mock(UnderstandingModel.class);
    final RecallImageSource images = mock(RecallImageSource.class);
    final RecallEmbedder embedder = mock(RecallEmbedder.class);
    final RecallQuota quota = mock(RecallQuota.class);
    AssetUnderstandingService service;
    long id;

    @BeforeEach void setUp() {
        id = reset().assetId();
        claim("t1", NOW);
        when(images.load(any())).thenReturn(new byte[]{1});
        when(model.understand(any())).thenReturn(RESULT);
        when(embedder.embedAll(any())).thenReturn(List.of(VECTOR,VECTOR));
        when(quota.tryAcquire(RecallQuota.Kind.UNDERSTAND,99)).thenReturn(true);
        service = new AssetUnderstandingService(assets,images,model,embedder,index,quota,usage,CLOCK,"flash");
    }

    AssetRepository.CloudUpsert reset() { return assets.upsertCloudPending(42,5,99,NOW,16,9); }
    void claim(String token,Instant now) { assertThat(assets.claim(id,token,now,now.plusSeconds(300))).isTrue(); }
    Asset state() { return assets.findById(id).orElseThrow(); }
    List<RecallHit> hits() { return index.search(new RecallScope(99,List.of(5L)),VECTOR,Set.of("红色"),20); }

    @Test void publishesOneSearchableSegmentWithUsageAndExperimentDocuments() {
        service.process(id,"t1");
        assertThat(state().status()).isEqualTo(AssetStatus.READY);
        assertThat(hits()).hasSize(1);
        assertThat(hits().getFirst().lexical()).isOne();
        verify(embedder).embedAll(List.of(RecallDocuments.describe(U),RecallDocuments.textForVector(U)));
        verify(usage).recordSuccess(99,ModelTask.RECALL_UNDERSTANDING,null,ModelProvider.DASHSCOPE,
                "flash",CostSource.PLATFORM,new ModelUsageSnapshot(21L,9L,1,null));
    }

    @Test void retriesAfterOneAndFiveMinutesAndFailsThirdTime() {
        when(model.understand(any())).thenThrow(new UnderstandingModel.RetryableException("RATE_LIMITED"));
        service.process(id,"t1");
        assertThat(state().nextAttemptAt()).isEqualTo(NOW.plusSeconds(60));
        claim("t2",NOW.plusSeconds(60)); service.process(id,"t2");
        assertThat(state().nextAttemptAt()).isEqualTo(NOW.plusSeconds(300));
        claim("t3",NOW.plusSeconds(300)); service.process(id,"t3");
        assertThat(state().status()).isEqualTo(AssetStatus.FAILED);
        assertThat(state().failCode()).isEqualTo("RATE_LIMITED");
    }

    @Test void rejectedModelDoesNotRetry() {
        when(model.understand(any())).thenThrow(new IllegalStateException("MODEL_REJECTED"));
        service.process(id,"t1");
        assertThat(state().status()).isEqualTo(AssetStatus.FAILED);
        assertThat(state().failCode()).isEqualTo("MODEL_REJECTED");
    }

    @Test void exhaustedQuotaDefersToNextShanghaiMorning() {
        when(quota.tryAcquire(any(),anyLong())).thenReturn(false);
        service.process(id,"t1");
        assertThat(state().nextAttemptAt()).isEqualTo(Instant.parse("2030-01-01T16:05:00Z"));
        assertThat(state().failCode()).isEqualTo("QUOTA");
        verifyNoInteractions(model);
    }

    @Test void writeFailureCannotPublishReady() {
        doThrow(new RuntimeException()).when(index).upsert(anyList());
        service.process(id,"t1");
        assertThat(state().status()).isEqualTo(AssetStatus.PENDING);
        assertThat(state().failCode()).isEqualTo("INDEX_ERROR");
    }

    @Test void unclaimedWorkIsIgnored() {
        reset(); service.process(id,"t1");
        verifyNoInteractions(images,model);
    }

    @Test void oldSuccessCannotOverwriteNewClaim() {
        when(model.understand(any())).thenAnswer(call -> { reset(); claim("t2",NOW); return RESULT; });
        service.process(id,"t1");
        assertThat(state().claimToken()).isEqualTo("t2");
        assertThat(hits()).isEmpty();
    }

    @Test void oldFailureCannotRetryNewClaim() {
        when(model.understand(any())).thenAnswer(call -> {
            reset(); claim("t2",NOW);
            throw new UnderstandingModel.RetryableException("MODEL_5XX");
        });
        service.process(id,"t1");
        assertThat(state().claimToken()).isEqualTo("t2");
        assertThat(state().status()).isEqualTo(AssetStatus.PROCESSING);
    }

    @Test void goneImageStaysDeleting() {
        when(images.load(any())).thenAnswer(call -> {
            assets.markDeletingByPicture(42); throw new RecallImageSource.GoneException();
        });
        service.process(id,"t1");
        assertThat(state().status()).isEqualTo(AssetStatus.DELETING);
        assertThat(hits()).isEmpty();
        verifyNoInteractions(model);
    }

    @Test void lateGoneCannotDeleteReplacement() {
        when(images.load(any())).thenAnswer(call -> {reset(); claim("t2",NOW); throw new RecallImageSource.GoneException();});
        service.process(id,"t1");
        assertThat(state().claimToken()).isEqualTo("t2");
        verifyNoInteractions(model);
    }

    @Test void replacementDuringIndexWriteRetractsOnlyObsoleteVersion() {
        doAnswer(call -> { reset(); claim("t2",NOW); return call.callRealMethod(); }).when(index).upsert(anyList());
        service.process(id,"t1");
        assertThat(state().claimToken()).isEqualTo("t2");
        assertThat(hits()).isEmpty();
    }

    @Test void deletedAssetCannotLeaveLateIndexEntry() {
        doAnswer(call -> {
            assets.markDeletingByPicture(42); index.removeByAsset(id); assets.deleteIfDeleting(id);
            return call.callRealMethod();
        }).when(index).upsert(anyList());
        service.process(id,"t1");
        assertThat(assets.findById(id)).isEmpty();
        assertThat(hits()).isEmpty();
    }

    @Test void delayedCleanupCannotRemoveNewReadyVersion() {
        service.process(id,"t1");
        var removed = reset().removedSegmentIds();
        claim("t2",NOW); service.process(id,"t2");
        index.removeSegments(removed);
        assertThat(hits()).extracting(RecallHit::segmentId).containsExactly(assets.findSegment(id,1).orElseThrow().id());
    }

    @Test void interruptedPublishIsRecoveredAfterLeaseExpiry() {
        var interrupted = mock(AssetRepository.class, org.mockito.AdditionalAnswers.delegatesTo(assets));
        doThrow(new AssertionError("simulated process exit")).when(interrupted).markReady(id,"t1");
        var first = new AssetUnderstandingService(interrupted,images,model,embedder,index,quota,usage,CLOCK,"flash");
        assertThatThrownBy(() -> first.process(id,"t1")).isInstanceOf(AssertionError.class);
        long old = hits().getFirst().segmentId();
        assertThat(assets.existingReadySegments(List.of(old))).isEmpty();
        assets.releaseExpiredLeases(NOW.plusSeconds(301)); claim("t3",NOW.plusSeconds(301));
        service.process(id,"t3");
        assertThat(hits()).hasSize(1);
        assertThat(hits().getFirst().segmentId()).isNotEqualTo(old);
        verify(index).removeSegments(List.of(old));
    }

    @Test void lostReadyAcknowledgementDoesNotUnpublishCommittedVersion() {
        var ambiguous = mock(AssetRepository.class, org.mockito.AdditionalAnswers.delegatesTo(assets));
        doAnswer(call -> {
            assets.markReady(id,"t1");
            throw new org.springframework.dao.DataAccessResourceFailureException("reply lost");
        }).when(ambiguous).markReady(id,"t1");
        var first = new AssetUnderstandingService(ambiguous,images,model,embedder,index,quota,usage,CLOCK,"flash");
        first.process(id,"t1");
        assertThat(state().status()).isEqualTo(AssetStatus.READY);
        assertThat(hits()).extracting(RecallHit::segmentId).containsExactly(assets.findSegment(id,1).orElseThrow().id());
    }
}
