package com.li.lipicturecloud.application.recall;

import java.time.Instant;

/** A private selection is independent of model-generated reasons and ordinary search rankings. */
public record KeptItem(long assetId, long rev, String queryText, Instant keptAt, String note, String origin,
                       Long pictureId, String thumbnailUrl, Integer width, Integer height, Instant capturedAt,
                       String fileName, String kind, Long deviceId, String deviceName, String sourceStatus) {
    static KeptItem from(KeepLookup.KeptRecord record, RecallResultItem item) {
        return new KeptItem(item.assetId(), record.rev(), record.queryText(), record.keptAt(), record.note(),
                item.origin(), item.pictureId(), item.thumbnailUrl(), item.width(), item.height(), item.capturedAt(),
                item.fileName(), item.kind(), item.deviceId(), item.deviceName(), item.sourceStatus());
    }

    @Override public String toString() { return "KeptItem[assetId=" + assetId + "]"; }
}
