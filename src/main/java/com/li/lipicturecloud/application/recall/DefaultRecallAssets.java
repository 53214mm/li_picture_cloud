package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.AssetRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

@Slf4j
@RequiredArgsConstructor
public class DefaultRecallAssets implements RecallAssets {
    private final AssetRepository assets;
    private final RecallIndex index;
    private final RecallWorker worker;
    private final Clock clock;

    @Override public void pictureStored(long id,Long space,long owner,Instant captured,Integer width,Integer height,boolean replaced) {
        if (space == null) return;
        var upsert=assets.upsertCloudPending(id,space,owner,captured,width,height);
        AfterCommit.run(() -> {
            if (!upsert.removedSegmentIds().isEmpty()) {
                try { index.removeSegments(upsert.removedSegmentIds()); }
                catch (RuntimeException e) { log.warn("recall_cleanup_deferred assetId={} error={}",upsert.assetId(),e.getClass().getSimpleName()); }
            }
            worker.nudge();
        });
    }
    @Override public void pictureRemoved(long id) { assets.markDeletingByPicture(id); AfterCommit.run(worker::nudge); }
    @Override public void spaceRemoved(long id) { assets.markDeletingBySpace(id); AfterCommit.run(worker::nudge); }

    @Override public Map<Long,String> statusByPictureIds(Collection<Long> ids) {
        return labels(assets.statusByPictureIds(ids));
    }

    private Map<Long,String> labels(Map<Long,com.li.lipicturecloud.domain.recall.AssetStatus> statuses) {
        Map<Long,String> result=new HashMap<>();
        statuses.forEach((id,status) -> {
            switch(status) {
                case PROCESSING, PENDING -> result.put(id,"PROCESSING");
                case READY, FAILED -> result.put(id,status.name());
                case DELETING -> { }
            }
        });
        return result;
    }
    @Override public boolean retry(long id) {
        boolean reset=assets.findByPictureId(id).map(a -> assets.resetFailed(a.id(),clock.instant())).orElse(false);
        if (reset) AfterCommit.run(worker::nudge);
        return reset;
    }

    @Override public void documentStored(long id, long spaceId, long owner, String fileName, Instant capturedAt) {
        assets.createDocumentPending(id, spaceId, owner, fileName, capturedAt);
        AfterCommit.run(worker::nudge);
    }
    @Override public void documentRemoved(long id) {
        assets.markDeletingByDocument(id);
        AfterCommit.run(worker::nudge);
    }
    @Override public Map<Long,String> statusByDocumentIds(Collection<Long> ids) {
        return labels(assets.statusByDocumentIds(ids));
    }
    @Override public Map<Long, Integer> readyPagesByDocumentIds(Collection<Long> ids) {
        return assets.readyPagesByDocumentIds(ids);
    }
    @Override public boolean retryDocument(long id) {
        boolean reset = assets.findByDocumentId(id).map(a -> assets.resetFailed(a.id(),clock.instant())).orElse(false);
        if (reset) AfterCommit.run(worker::nudge);
        return reset;
    }

    @Override public void textDocumentStored(long id, long spaceId, long owner, String fileName, Instant capturedAt) {
        assets.createTextDocumentPending(id, spaceId, owner, fileName, capturedAt);
        AfterCommit.run(worker::nudge);
    }
    @Override public Map<Long, String> failCodesByDocumentIds(Collection<Long> ids) {
        return assets.failCodesByDocumentIds(ids);
    }
}
