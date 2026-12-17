package com.li.lipicturecloud.application.recall;

import java.time.Instant;
import java.util.List;

public record RecallResultItem(long assetId, String origin, Long pictureId, String thumbnailUrl, Integer width,
                               Integer height, Instant capturedAt, String fileName, String reason,
                               String kind, Long documentId, List<PageHit> pages, int morePages,
                               Long deviceId, String deviceName, String sourceStatus) {
    public RecallResultItem(long assetId, String origin, Long pictureId, String thumbnailUrl, Integer width,
                            Integer height, Instant capturedAt, String fileName, String reason,
                            String kind, Long documentId, List<PageHit> pages, int morePages) {
        this(assetId, origin, pictureId, thumbnailUrl, width, height, capturedAt, fileName, reason,
                kind, documentId, pages, morePages, null, null, null);
    }

    public record PageHit(int pageNo, String evidence) { }
}
