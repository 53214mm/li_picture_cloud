package com.li.lipicturecloud.application.recall;

import java.time.Instant;
import java.util.List;

public record RecallResultItem(long assetId, String origin, Long pictureId, String thumbnailUrl, Integer width,
                               Integer height, Instant capturedAt, String fileName, String reason,
                               String kind, Long documentId, List<PageHit> pages, int morePages) {
    public record PageHit(int pageNo, String evidence) { }
}
