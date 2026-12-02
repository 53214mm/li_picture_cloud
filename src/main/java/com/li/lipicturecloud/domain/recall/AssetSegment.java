package com.li.lipicturecloud.domain.recall;

public record AssetSegment(long id, long assetId, int pageNo, Understanding understanding, String model,
                           String promptVersion) { }
