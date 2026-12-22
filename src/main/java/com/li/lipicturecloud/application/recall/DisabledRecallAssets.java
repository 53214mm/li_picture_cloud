package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.AssetRepository;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;

public class DisabledRecallAssets implements RecallAssets {
    private AssetRepository assets;

    @Autowired(required = false)
    public void setAssetRepository(AssetRepository assets) { this.assets = assets; }

    @Override public void pictureStored(long id, Long space, long owner, Instant captured,
                                        Integer width, Integer height, boolean replaced) {
        if (assets != null && replaced && space != null) {
            assets.resetCloudIfPresent(id, space, owner, captured, width, height);
        }
    }
    @Override public void pictureRemoved(long id) {
        if (assets != null) assets.markDeletingByPicture(id);
    }
    @Override public void spaceRemoved(long id) {
        if (assets != null) assets.markDeletingBySpace(id);
    }
    @Override public Map<Long,String> statusByPictureIds(Collection<Long> ids) { return Map.of(); }
    @Override public boolean retry(long id) { return false; }

    @Override public void documentStored(long id, long spaceId, long owner, String name, Instant at) {}
    @Override public void documentRemoved(long id) {}
    @Override public Map<Long,String> statusByDocumentIds(Collection<Long> ids) { return Map.of(); }
    @Override public Map<Long, Integer> readyPagesByDocumentIds(Collection<Long> ids) { return Map.of(); }
    @Override public boolean retryDocument(long id) { return false; }

    @Override public void textDocumentStored(long id, long spaceId, long owner, String name, Instant at) {}
    @Override public Map<Long, String> failCodesByDocumentIds(Collection<Long> ids) { return Map.of(); }
}
