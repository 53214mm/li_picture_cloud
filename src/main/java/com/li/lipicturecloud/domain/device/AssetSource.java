package com.li.lipicturecloud.domain.device;

import java.time.Instant;

public record AssetSource(long id, long userId, long deviceId, String folderPath, SourceStatus status,
                          Integer fileCountHint, Instant createdAt, Instant updatedAt, Instant revokedAt) {
    @Override public String toString() { return "AssetSource[id=" + id + ", status=" + status + "]"; }
}
