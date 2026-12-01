package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.domain.airuntime.*;
import com.li.lipicturecloud.domain.recall.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

@Slf4j
@RequiredArgsConstructor
public class AssetUnderstandingService {
    private final AssetRepository assets;
    private final RecallImageSource images;
    private final UnderstandingModel model;
    private final RecallEmbedder embedder;
    private final RecallIndex index;
    private final RecallQuota quota;
    private final ModelUsageService usage;
    private final Clock clock;
    private final String modelName;

    public void process(long id, String token) {
        Asset a = assets.findById(id).orElse(null);
        if (a == null || a.status() != AssetStatus.PROCESSING || !token.equals(a.claimToken())) return;
        if (!quota.tryAcquire(RecallQuota.Kind.UNDERSTAND, a.ownerUserId())) {
            var next = clock.instant().atZone(ZoneId.of("Asia/Shanghai")).plusDays(1).with(LocalTime.of(0,5));
            assets.markRetry(id,token,"QUOTA",next.toInstant());
            return;
        }
        UnderstandingModel.Result result;
        try {
            result = model.understand(images.load(a));
        } catch (RecallImageSource.GoneException gone) {
            assets.markDeletingIfClaimed(id,token);
            return;
        } catch (UnderstandingModel.RetryableException transientFailure) {
            if (retry(a,token,transientFailure.code())) recordFailure(a,transientFailure.code());
            return;
        } catch (IllegalStateException rejected) {
            if (assets.markFailed(id,token,"MODEL_REJECTED")) recordFailure(a,"MODEL_REJECTED");
            return;
        }
        Understanding u = result.understanding();
        Long staged = null;
        try {
            List<float[]> vectors = embedder.embedAll(List.of(RecallDocuments.describe(u), RecallDocuments.textForVector(u)));
            var write = assets.replaceSegmentIfClaimed(id,token,u,result.model(),result.promptVersion());
            if (write.isEmpty()) return;
            staged = write.get().segmentId();
            index.removeSegments(write.get().replacedSegmentIds());
            index.upsert(List.of(new IndexedSegment(staged,id,a.origin(),
                    a.origin() == AssetOrigin.DEVICE ? a.ownerUserId() : null, a.spaceId(), a.capturedAt(),
                    RecallTerms.of(RecallDocuments.fullText(u)),vectors.get(0),vectors.get(1))));
            if (!assets.markReady(id,token)) {
                retract(staged);
                return;
            }
        } catch (RuntimeException failure) {
            if (staged != null) retract(staged);
            retry(a,token,"INDEX_ERROR");
            return;
        }
        usage.recordSuccess(a.ownerUserId(),ModelTask.RECALL_UNDERSTANDING,null,ModelProvider.DASHSCOPE,
                result.model(),CostSource.PLATFORM,new ModelUsageSnapshot(result.inputTokens(),result.outputTokens(),1,null));
    }

    private void retract(long segmentId) {
        try {
            index.removeSegments(List.of(segmentId));
        } catch (RuntimeException e) {
            log.warn("recall_compensation_failed segmentId={} error={}",segmentId,e.getClass().getSimpleName());
        }
    }

    private boolean retry(Asset a,String token,String code) {
        if (a.attempts() >= 3) return assets.markFailed(a.id(),token,code);
        Duration delay = Duration.ofMinutes(a.attempts() == 1 ? 1 : 5);
        return assets.markRetry(a.id(),token,code,clock.instant().plus(delay));
    }

    private void recordFailure(Asset a,String code) {
        usage.recordFailure(a.ownerUserId(),ModelTask.RECALL_UNDERSTANDING,null,ModelProvider.DASHSCOPE,
                modelName,CostSource.PLATFORM,code);
    }
}
