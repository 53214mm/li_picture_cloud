package com.li.lipicturecloud.application.recall;

import com.li.lipicturecloud.domain.recall.AssetOrigin;

import java.time.Instant;
import java.util.Set;

public record IndexedSegment(long segmentId, long assetId, AssetOrigin origin, Long ownerUserId, Long spaceId,
                             Instant capturedAt, Set<String> terms, float[] descVector, float[] textVector) {
    public IndexedSegment {
        if (origin == null || (origin == AssetOrigin.CLOUD) != (spaceId != null)
                || (origin == AssetOrigin.DEVICE) != (ownerUserId != null)) {
            throw new IllegalArgumentException("Invalid recall scope");
        }
        terms = Set.copyOf(terms);
    }
}
