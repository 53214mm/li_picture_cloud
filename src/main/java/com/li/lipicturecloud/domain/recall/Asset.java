package com.li.lipicturecloud.domain.recall;

import java.time.Instant;

public record Asset(long id, AssetKind kind, AssetOrigin origin, long ownerUserId, Long spaceId, Long pictureId,
                    Long sourceId, String contentHash, String fileName, Instant capturedAt, Integer width,
                    Integer height, AssetStatus status, String failCode, int attempts, Instant nextAttemptAt,
                    Instant leaseUntil, String claimToken, Long documentId) { }
