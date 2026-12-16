package com.li.lipicturecloud.application.device;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.airuntime.*;
import com.li.lipicturecloud.domain.device.*;
import com.li.lipicturecloud.domain.recall.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.client.RestClientResponseException;

import java.time.*;
import java.util.*;

import static com.li.lipicturecloud.application.recall.RecallQuota.Kind.UNDERSTAND;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeviceAssetIngestServiceTest {
    static final String HASH = "a".repeat(64);
    static final Instant NOW = Instant.parse("2026-12-16T15:59:00Z");
    final DeviceContext dev = new DeviceContext(7, 9, "pc");
    final DeviceRepository devices = mock(DeviceRepository.class);
    final AssetRepository assets = mock(AssetRepository.class);
    final RecallIndex index = mock(RecallIndex.class);
    final RecallQuota quota = mock(RecallQuota.class);
    final ModelUsageService usage = mock(ModelUsageService.class);
    final RecallEmbedder embedder = mock(RecallEmbedder.class);
    final UnderstandingModel model = mock(UnderstandingModel.class);
    final DeviceAssetUpload upload = new DeviceAssetUpload(HASH, "d:/private\\test.png", NOW, 80, 60,
            "文 字", new byte[]{-1,-40,0});
    final Understanding expected = new Understanding("文字", "app", "blue", "summary", List.of());
    final Clock clock = mock(Clock.class);
    final DeviceAssetIngestService service = new DeviceAssetIngestService(devices, assets, model, embedder,
            index, quota, usage, clock, TransactionOperations.withoutTransaction(), 2097152, "flash");

    private DeviceAssetIngestService serviceAt(Instant now) {
        return new DeviceAssetIngestService(devices, assets, model, embedder, index, quota, usage,
                Clock.fixed(now, ZoneOffset.UTC), TransactionOperations.withoutTransaction(), 2097152, "flash");
    }

    private Optional<AssetSource> source(SourceStatus status) {
        return Optional.of(new AssetSource(3,9,7,"folder",status,1,NOW,NOW,null));
    }

    @BeforeEach void setup() {
        when(clock.instant()).thenReturn(NOW);
        when(clock.withZone(any())).thenAnswer(call -> Clock.fixed(clock.instant(), call.getArgument(0)));
        when(devices.activeSource(7)).thenReturn(source(SourceStatus.ACTIVE));
        when(devices.lockActiveSource(3)).thenReturn(true);
        when(quota.forCurrentDay()).thenReturn(quota);
        when(quota.tryAcquire(UNDERSTAND,9)).thenReturn(true);
        when(model.understandBrief(any())).thenReturn(new UnderstandingModel.Result(
                new Understanding("ignored","app","blue","summary",List.of()),"flash","brief",10,20));
        when(embedder.embedAll(anyList())).thenReturn(List.of(new float[]{1},new float[]{2}));
        when(assets.createDeviceProcessing(9,3,HASH,"test.png",NOW,80,60,expected,"flash","brief"))
                .thenReturn(new AssetRepository.DeviceWrite(4,5));
        when(assets.markDeviceReady(4)).thenReturn(true);
    }

    private Asset existing(AssetStatus status) {
        Asset a = mock(Asset.class);
        when(a.id()).thenReturn(11L);
        when(a.status()).thenReturn(status);
        return a;
    }

    private DeviceApiException failure(int status, String code) {
        var e = catchThrowableOfType(DeviceApiException.class, () -> service.ingest(dev,upload));
        assertThat(e).isNotNull();
        assertThat(e.status().value()).isEqualTo(status);
        assertThat(e.code()).isEqualTo(code);
        return e;
    }

    @Test void happyPathWritesProcessingThenIndexThenReady() {
        assertThat(service.ingest(dev,upload)).isEqualTo(new IngestResult(4,AssetStatus.READY,false));
        var order = inOrder(quota,model,embedder,assets,index,devices);
        order.verify(quota).tryAcquire(UNDERSTAND,9);
        order.verify(model).understandBrief(upload.image());
        order.verify(embedder).embedAll(List.of(RecallDocuments.describe(expected),RecallDocuments.textForVector(expected)));
        order.verify(assets).createDeviceProcessing(9,3,HASH,"test.png",NOW,80,60,expected,"flash","brief");
        order.verify(index).upsert(argThat(rows -> rows.size()==1 && rows.getFirst().origin()==AssetOrigin.DEVICE
                && rows.getFirst().ownerUserId()==9 && rows.getFirst().spaceId()==null
                && rows.getFirst().capturedAt().equals(NOW) && rows.getFirst().segmentId()==5));
        order.verify(devices).lockActiveSource(3);
        order.verify(assets).markDeviceReady(4);
    }

    @Test void ocrTextIsNormalizedIntoSegment() {
        service.ingest(dev,upload);
        verify(assets).createDeviceProcessing(9,3,HASH,"test.png",NOW,80,60,expected,"flash","brief");
        assertThat(upload.toString()).doesNotContain("private","文 字",HASH);
    }

    @Test void readyDuplicateSkipsModelAndQuota() {
        var ready = existing(AssetStatus.READY);
        when(assets.findDeviceAsset(3,HASH)).thenReturn(Optional.of(ready));
        assertThat(service.ingest(dev,upload)).isEqualTo(new IngestResult(11,AssetStatus.READY,true));
        verifyNoInteractions(quota,model,index,usage);
    }

    @Test void staleProcessingRowIsReplaced() {
        var stale = existing(AssetStatus.PROCESSING);
        when(assets.findDeviceAsset(3,HASH)).thenReturn(Optional.of(stale));
        service.ingest(dev,upload);
        var order = inOrder(index,assets,quota);
        order.verify(index).removeByAsset(11);
        order.verify(assets).deleteDeviceAsset(11);
        order.verify(quota).tryAcquire(UNDERSTAND,9);
    }

    @Test void pausedSourceIs409WithoutModelCall() {
        when(devices.activeSource(7)).thenReturn(source(SourceStatus.PAUSED));
        failure(409,"SOURCE_NOT_ACTIVE");
        verifyNoInteractions(quota,model,assets);
    }

    @Test void quotaExceededIs429WithoutModelCall() {
        when(quota.tryAcquire(UNDERSTAND,9)).thenReturn(false);
        assertThat(failure(429,"QUOTA_EXCEEDED").retryAfterSeconds()).isEqualTo(360L);
        verifyNoInteractions(model);
    }

    @ParameterizedTest
    @CsvSource({"2026-12-16T16:02:00Z,180", "2026-12-16T16:04:59.500Z,1", "2026-12-16T16:05:00Z,86400"})
    void quotaWaitsUntilNextShanghai0005(Instant now, long seconds) {
        when(quota.tryAcquire(UNDERSTAND,9)).thenReturn(false);
        var e = catchThrowableOfType(DeviceApiException.class, () -> serviceAt(now).ingest(dev,upload));
        assertThat(e.status().value()).isEqualTo(429);
        assertThat(e.code()).isEqualTo("QUOTA_EXCEEDED");
        assertThat(e.retryAfterSeconds()).isEqualTo(seconds);
        verifyNoInteractions(model);
    }

    @Test void retryableModelFailureReleasesQuotaAnd503() {
        when(model.understandBrief(any())).thenThrow(new UnderstandingModel.RetryableException("TIMEOUT"));
        assertThat(failure(503,"RETRY_LATER").retryAfterSeconds()).isEqualTo(60L);
        verify(quota).release(UNDERSTAND,9);
        verify(usage).recordFailure(9, ModelTask.RECALL_UNDERSTANDING,null,ModelProvider.DASHSCOPE,
                "flash",CostSource.PLATFORM,"TIMEOUT");
    }

    @Test void modelRejectionIs422() {
        when(model.understandBrief(any())).thenThrow(new IllegalStateException());
        failure(422,"MODEL_REJECTED");
        verify(quota,never()).release(any(),anyLong());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void embeddingFailureIs503AndNothingWritten(CapturedOutput output) {
        when(embedder.embedAll(anyList())).thenThrow(new IllegalStateException("private-error-marker"));
        failure(503,"RETRY_LATER");
        assertThat(output.getAll()).contains("device_ingest_failed deviceId=7 exception=IllegalStateException")
                .contains("stage=embed")
                .doesNotContain("private-error-marker");
        verify(quota,never()).release(any(),anyLong());
        verify(assets,only()).findDeviceAsset(3,HASH);
        verifyNoInteractions(index);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void retryAfterEmbeddingFailureChargesOnceAndLogsOnlySafeFields(CapturedOutput output) {
        var upstream = new RestClientResponseException("sensitive message", 502, "sensitive status",
                null, "sensitive body".getBytes(), null);
        when(embedder.embedAll(anyList())).thenThrow(upstream).thenReturn(List.of(new float[]{1}, new float[]{2}));
        failure(503,"RETRY_LATER");
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        assertThat(service.ingest(dev,upload)).isEqualTo(new IngestResult(4,AssetStatus.READY,false));
        verify(model,only()).understandBrief(any());
        verify(quota).tryAcquire(UNDERSTAND,9);
        verify(quota,never()).release(any(),anyLong());
        verify(usage,only()).recordSuccess(9,ModelTask.RECALL_UNDERSTANDING,null,ModelProvider.DASHSCOPE,
                "flash",CostSource.PLATFORM,new ModelUsageSnapshot(10L,20L,1,null));
        assertThat(output.getAll()).contains("device_ingest_failed", "stage=embed", "status=502",
                "exception=RestClientResponseException").doesNotContain("sensitive", HASH, "test.png", "文 字");
    }

    @Test void retryWindowStartsAtFirstFailureAndDoesNotSlide() {
        when(embedder.embedAll(anyList())).thenReturn(List.of());
        failure(503,"RETRY_LATER");
        when(clock.instant()).thenReturn(NOW.plusSeconds(899));
        failure(503,"RETRY_LATER");
        verify(model).understandBrief(any());
        when(clock.instant()).thenReturn(NOW.plusSeconds(901));
        failure(503,"RETRY_LATER");
        verify(model,times(2)).understandBrief(any());
    }

    @Test void retryCacheEvictsOldestOfFiveHundredEntries() {
        when(embedder.embedAll(anyList())).thenReturn(List.of());
        failure(503,"RETRY_LATER");
        for (int i = 1; i <= 500; i++) {
            var other = new DeviceAssetUpload("%064x".formatted(i), "image.png", NOW, 80, 60, null, upload.image());
            assertThatThrownBy(() -> service.ingest(dev,other)).hasMessage("RETRY_LATER");
        }
        var second = new DeviceAssetUpload("%064x".formatted(1), "image.png", NOW, 80, 60, null, upload.image());
        assertThatThrownBy(() -> service.ingest(dev,second)).hasMessage("RETRY_LATER");
        verify(model,times(501)).understandBrief(any());
        failure(503,"RETRY_LATER");
        verify(model,times(502)).understandBrief(any());
    }

    @Test void failedResultIsIsolatedBySourceAndClearedAfterSuccessfulRetry() {
        when(embedder.embedAll(anyList())).thenReturn(List.of());
        failure(503,"RETRY_LATER");
        when(devices.activeSource(7)).thenReturn(Optional.of(new AssetSource(8,9,7,"other",SourceStatus.ACTIVE,1,NOW,NOW,null)));
        failure(503,"RETRY_LATER");
        verify(model,times(2)).understandBrief(any());
        when(devices.activeSource(7)).thenReturn(source(SourceStatus.ACTIVE));
        when(embedder.embedAll(anyList())).thenReturn(List.of(new float[]{1},new float[]{2}));
        assertThat(service.ingest(dev,upload).status()).isEqualTo(AssetStatus.READY);
        verify(model,times(2)).understandBrief(any());
        // Simulate a later deletion: the repository again has no READY row.
        service.ingest(dev,upload);
        verify(model,times(3)).understandBrief(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"write", "index", "ready"})
    @ExtendWith(OutputCaptureExtension.class)
    void subsequentFailuresLogStageAndRetryWithoutUnderstanding(String stage, CapturedOutput output) {
        var error = new IllegalStateException("private marker");
        switch (stage) {
            case "write" -> when(assets.createDeviceProcessing(9,3,HASH,"test.png",NOW,80,60,expected,"flash","brief"))
                    .thenThrow(error).thenReturn(new AssetRepository.DeviceWrite(4,5));
            case "index" -> doThrow(error).doNothing().when(index).upsert(anyList());
            case "ready" -> when(assets.markDeviceReady(4)).thenThrow(error).thenReturn(true);
        }
        failure(503,"RETRY_LATER");
        assertThat(service.ingest(dev,upload).status()).isEqualTo(AssetStatus.READY);
        verify(model).understandBrief(any());
        assertThat(output.getAll()).contains("stage=" + stage).doesNotContain("private marker");
    }

    @Test void indexFailureDeletesRowsAnd503() {
        doThrow(new IllegalStateException()).when(index).upsert(anyList());
        failure(503,"RETRY_LATER");
        verify(index).removeSegments(List.of(5L));
        verify(assets).deleteDeviceAsset(4);
    }

    @Test void sourceRevokedBeforeReadyRemovesIndexAnd409() {
        when(devices.lockActiveSource(3)).thenReturn(false);
        failure(409,"SOURCE_NOT_ACTIVE");
        verify(index).removeSegments(List.of(5L));
        verify(assets).deleteDeviceAsset(4);
        verify(assets,never()).markDeviceReady(anyLong());
    }

    @Test void pauseDuringReadyDoesNotBillAgainWhenSameSourceResumes() {
        when(devices.lockActiveSource(3)).thenReturn(false, true);
        failure(409,"SOURCE_NOT_ACTIVE");
        when(devices.activeSource(7)).thenReturn(source(SourceStatus.PAUSED));
        failure(409,"SOURCE_NOT_ACTIVE");
        when(devices.activeSource(7)).thenReturn(source(SourceStatus.ACTIVE));
        assertThat(service.ingest(dev,upload).status()).isEqualTo(AssetStatus.READY);
        verify(model).understandBrief(any());
        verify(quota).tryAcquire(UNDERSTAND,9);
        verify(assets,times(2)).createDeviceProcessing(9,3,HASH,"test.png",NOW,80,60,expected,"flash","brief");
    }

    @Test void concurrentDuplicateReturnsExisting() {
        var ready = existing(AssetStatus.READY);
        when(assets.findDeviceAsset(3,HASH)).thenReturn(Optional.empty()).thenReturn(Optional.of(ready));
        when(assets.createDeviceProcessing(9,3,HASH,"test.png",NOW,80,60,expected,"flash","brief"))
                .thenThrow(new DuplicateKeyException("race"));
        assertThat(service.ingest(dev,upload)).isEqualTo(new IngestResult(11,AssetStatus.READY,true));
        verifyNoInteractions(index);
    }

    @Test void inFlightDuplicateCannotDeleteLiveProcessingRow() {
        doAnswer(call -> {
            failure(503,"RETRY_LATER");
            return null;
        }).when(index).upsert(anyList());
        assertThat(service.ingest(dev,upload).duplicated()).isFalse();
        verify(assets,never()).deleteDeviceAsset(anyLong());
        verify(model,times(1)).understandBrief(any());
    }

    @Test void concurrentProcessingIsNeverReportedReady() {
        var busy = existing(AssetStatus.PROCESSING);
        when(assets.findDeviceAsset(3,HASH)).thenReturn(Optional.empty()).thenReturn(Optional.of(busy));
        when(assets.createDeviceProcessing(9,3,HASH,"test.png",NOW,80,60,expected,"flash","brief"))
                .thenThrow(new DuplicateKeyException("race"));
        failure(503,"RETRY_LATER");
    }

    @Test void usageRecordedWithoutContent() {
        service.ingest(dev,upload);
        verify(usage,only()).recordSuccess(9,ModelTask.RECALL_UNDERSTANDING,null,ModelProvider.DASHSCOPE,
                "flash",CostSource.PLATFORM,new ModelUsageSnapshot(10L,20L,1,null));
    }

    @Test void lookupOnlyUsesCurrentSource() {
        when(assets.readyDeviceAssetsByHashes(3,List.of(HASH))).thenReturn(Map.of(HASH,4L));
        assertThat(service.lookup(dev,List.of(HASH))).containsOnly(entry(HASH,4L));
        when(devices.activeSource(7)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.lookup(dev,List.of(HASH))).hasMessage("SOURCE_NOT_ACTIVE");
    }

    @Test void unknownCommitOutcomeDoesNotRemoveReadyIndex() {
        var transactions = mock(TransactionOperations.class);
        doThrow(new IllegalStateException("commit acknowledgement lost"))
                .when(transactions).executeWithoutResult(any());
        var ready = existing(AssetStatus.READY);
        when(assets.findById(4)).thenReturn(Optional.of(ready));
        var ingest = new DeviceAssetIngestService(devices, assets, model, embedder, index, quota, usage,
                Clock.fixed(NOW, ZoneOffset.UTC), transactions, 2097152, "flash");
        assertThatThrownBy(() -> ingest.ingest(dev,upload)).hasMessage("RETRY_LATER");
        verify(index,never()).removeSegments(any());
        verify(assets,never()).deleteDeviceAsset(anyLong());
    }

    @Test void lookupPermitsPausedAndUnavailableButNeverRevokedOrForeignSources() {
        when(assets.readyDeviceAssetsByHashes(3,List.of(HASH))).thenReturn(Map.of(HASH,4L));
        for (var status : List.of(SourceStatus.PAUSED,SourceStatus.UNAVAILABLE)) {
            when(devices.activeSource(7)).thenReturn(source(status));
            assertThat(service.lookup(dev,List.of(HASH))).containsOnly(entry(HASH,4L));
        }
        when(devices.activeSource(7)).thenReturn(source(SourceStatus.REVOKED));
        assertThatThrownBy(() -> service.lookup(dev,List.of(HASH))).hasMessage("SOURCE_NOT_ACTIVE");
        when(devices.activeSource(7)).thenReturn(source(SourceStatus.ACTIVE));
        assertThatThrownBy(() -> service.lookup(new DeviceContext(7,99,"pc"),List.of(HASH))).hasMessage("SOURCE_NOT_ACTIVE");
        verify(assets,times(2)).readyDeviceAssetsByHashes(anyLong(),any());
    }

    @Test void invalidUploadsFailBeforeAnyProcessing() {
        for (var bad : List.of(
                new DeviceAssetUpload(HASH.toUpperCase(),"a",NOW,1,1,null,upload.image()),
                new DeviceAssetUpload(HASH,"/",NOW,1,1,null,upload.image()),
                new DeviceAssetUpload(HASH,"a",NOW.plusSeconds(86401),1,1,null,upload.image()),
                new DeviceAssetUpload(HASH,"a",NOW,0,1,null,upload.image()),
                new DeviceAssetUpload(HASH,"a",NOW,1,100001,null,upload.image()),
                new DeviceAssetUpload(HASH,"a",NOW,1,1,null,new byte[2]),
                new DeviceAssetUpload(HASH,"a",NOW,1,1,null,Arrays.copyOf(upload.image(),1572865)))) {
            assertThatThrownBy(() -> service.ingest(dev,bad)).hasMessage("BAD_UPLOAD");
        }
        verifyNoInteractions(devices,assets,quota,model);
    }
}
