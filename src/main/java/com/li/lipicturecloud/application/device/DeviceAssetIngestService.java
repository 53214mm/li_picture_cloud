package com.li.lipicturecloud.application.device;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.airuntime.*;
import com.li.lipicturecloud.domain.device.*;
import com.li.lipicturecloud.domain.recall.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionOperations;

import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static com.li.lipicturecloud.application.recall.RecallQuota.Kind.UNDERSTAND;
import static org.springframework.http.HttpStatus.*;

@Slf4j
@RequiredArgsConstructor
public class DeviceAssetIngestService {
    private final DeviceRepository devices;
    private final AssetRepository assets;
    private final UnderstandingModel model;
    private final RecallEmbedder embedder;
    private final RecallIndex index;
    private final RecallQuota quota;
    private final ModelUsageService usage;
    private final Clock clock;
    private final TransactionOperations transactions;
    private final int maxBodyBytes;
    private final String modelName;

    // On this single backend, distinguish a live write from residue after a restart.
    private record UploadKey(long sourceId, String hash) {}
    private final Set<UploadKey> inFlight = ConcurrentHashMap.newKeySet();

    public Map<String,Long> lookup(DeviceContext device, List<String> hashes) {
        return assets.readyDeviceAssetsByHashes(source(device).id(), hashes);
    }

    public IngestResult ingest(DeviceContext device, DeviceAssetUpload request) {
        long start = System.nanoTime();
        var in = DeviceUploadValidator.validate(request, clock.instant(), maxBodyBytes);
        var current = source(device);
        if (current.status() != SourceStatus.ACTIVE) throw inactive();
        long source = current.id();
        var key = new UploadKey(source, in.contentHash());
        if (!inFlight.add(key)) throw later();
        try {
            var result = process(device.userId(), source, in);
            log.info("device_ingest result={} deviceId={} assetId={} ms={}",
                    result.duplicated() ? "duplicate" : "ready", device.deviceId(), result.assetId(),
                    (System.nanoTime() - start) / 1_000_000);
            return result;
        } catch (DeviceApiException error) {
            throw error;
        } catch (RuntimeException failure) {
            log.warn("device_ingest_failed deviceId={} exception={}", device.deviceId(), failure.getClass().getSimpleName());
            throw later();
        } finally {
            inFlight.remove(key);
        }
    }

    private AssetSource source(DeviceContext device) {
        return devices.activeSource(device.deviceId())
                .filter(s -> s.userId() == device.userId() && s.deviceId() == device.deviceId()
                        && s.status() != SourceStatus.REVOKED)
                .orElseThrow(DeviceAssetIngestService::inactive);
    }

    private IngestResult process(long owner, long source, DeviceAssetUpload in) {
        var existing = assets.findDeviceAsset(source, in.contentHash());
        if (existing.isPresent()) {
            Asset a = existing.get();
            if (a.status() == AssetStatus.READY) return duplicate(a);
            if (a.status() != AssetStatus.PROCESSING) throw later();
            index.removeByAsset(a.id());
            assets.deleteDeviceAsset(a.id());
        }

        var result = understand(owner, in.image());
        var m = result.understanding();
        var u = new Understanding(OcrText.normalize(in.ocrText()), m.app(), m.visual(), m.summary(), m.keywords());
        var vectors = embedder.embedAll(List.of(RecallDocuments.describe(u), RecallDocuments.textForVector(u)));
        if (vectors.size() != 2) throw later();
        AssetRepository.DeviceWrite write;
        try {
            write = assets.createDeviceProcessing(owner, source, in.contentHash(), in.fileName(), in.capturedAt(),
                    in.width(), in.height(), u, result.model(), result.promptVersion());
        } catch (DuplicateKeyException race) {
            return assets.findDeviceAsset(source, in.contentHash()).filter(a -> a.status() == AssetStatus.READY)
                    .map(DeviceAssetIngestService::duplicate).orElseThrow(DeviceAssetIngestService::later);
        }
        try {
            index.upsert(List.of(new IndexedSegment(write.segmentId(), write.assetId(), AssetOrigin.DEVICE, owner,
                    null, in.capturedAt(), RecallTerms.of(RecallDocuments.fullText(u)), vectors.get(0), vectors.get(1))));
        } catch (RuntimeException failure) {
            discard(write);
            throw failure;
        }
        try {
            transactions.executeWithoutResult(tx -> {
                if (!devices.lockActiveSource(source)) throw inactive();
                if (!assets.markDeviceReady(write.assetId())) throw later();
            });
        } catch (DeviceApiException rollback) {
            discard(write);
            throw rollback;
        } catch (RuntimeException failure) {
            // A lost commit acknowledgement may mean READY is already durable.
            assets.findById(write.assetId()).filter(a -> a.status() == AssetStatus.PROCESSING)
                    .ifPresent(a -> discard(write));
            throw failure;
        }
        return new IngestResult(write.assetId(), AssetStatus.READY, false);
    }

    private void discard(AssetRepository.DeviceWrite write) {
        // Leave PROCESSING recoverable if the vector store cannot confirm removal.
        index.removeSegments(List.of(write.segmentId()));
        assets.deleteDeviceAsset(write.assetId());
    }

    private UnderstandingModel.Result understand(long owner, byte[] image) {
        var day = quota.forCurrentDay();
        if (!day.tryAcquire(UNDERSTAND, owner)) {
            var now = ZonedDateTime.now(clock.withZone(ZoneId.of("Asia/Shanghai")));
            var reset = now.with(LocalTime.of(0, 5));
            if (!now.isBefore(reset)) reset = reset.plusDays(1);
            throw new DeviceApiException(TOO_MANY_REQUESTS, "QUOTA_EXCEEDED",
                    Duration.between(now, reset).plusNanos(999_999_999).toSeconds());
        }
        UnderstandingModel.Result result;
        try {
            result = model.understandBrief(image);
        } catch (UnderstandingModel.RetryableException failure) {
            day.release(UNDERSTAND, owner);
            recordFailure(owner, failure.code());
            throw later();
        } catch (IllegalStateException rejected) {
            recordFailure(owner, "MODEL_REJECTED");
            throw new DeviceApiException(UNPROCESSABLE_ENTITY, "MODEL_REJECTED");
        }
        usage.recordSuccess(owner, ModelTask.RECALL_UNDERSTANDING, null, ModelProvider.DASHSCOPE, result.model(),
                CostSource.PLATFORM, new ModelUsageSnapshot(result.inputTokens(), result.outputTokens(), 1, null));
        return result;
    }

    private void recordFailure(long owner, String code) {
        usage.recordFailure(owner, ModelTask.RECALL_UNDERSTANDING, null, ModelProvider.DASHSCOPE, modelName,
                CostSource.PLATFORM, code);
    }

    private static IngestResult duplicate(Asset asset) { return new IngestResult(asset.id(), AssetStatus.READY, true); }
    private static DeviceApiException inactive() { return new DeviceApiException(CONFLICT, "SOURCE_NOT_ACTIVE"); }
    private static DeviceApiException later() { return new DeviceApiException(SERVICE_UNAVAILABLE, "RETRY_LATER", 60L); }
}
