package com.li.lipicturecloud.application.recall;

public record RecallHit(long segmentId, long assetId, double score, double descSimilarity,
                        double textSimilarity, double lexical) { }
