package com.li.lipicturecloud.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.time.Duration;

@ConfigurationProperties("app.recall")
public record RecallProperties(boolean enabled, URI chatEndpoint, URI embeddingEndpoint, String apiKey,
                              String understandModel, String pickModel, String embeddingModel, int dimensions,
                              Duration understandTimeout, Duration pickTimeout, int workers,
                              int dailyUnderstandLimit, int dailySearchLimit,
                              String intentModel, String judgeModel, Duration intentTimeout, Duration judgeTimeout,
                              int judgeBatchSize, int judgeParallel, int judgeMaxRank, int manyPageSize) {
    @Override public String toString() { return "RecallProperties[enabled=" + enabled + "]"; }
}
