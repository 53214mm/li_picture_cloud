package com.li.lipicturecloud.application.recall;

import java.time.Instant;

public record RecallResultItem(long assetId, String origin, Long pictureId, String thumbnailUrl, Integer width,
                               Integer height, Instant capturedAt, String fileName, String reason) { }
