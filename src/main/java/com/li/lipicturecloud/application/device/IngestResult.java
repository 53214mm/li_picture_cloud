package com.li.lipicturecloud.application.device;

import com.li.lipicturecloud.domain.recall.AssetStatus;

public record IngestResult(long assetId, AssetStatus status, boolean duplicated) {}
