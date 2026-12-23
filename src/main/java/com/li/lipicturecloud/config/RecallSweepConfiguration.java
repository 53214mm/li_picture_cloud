package com.li.lipicturecloud.config;

import com.li.lipicturecloud.application.recall.CloudSegmentSweeper;
import com.li.lipicturecloud.application.recall.RecallIndex;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import com.li.lipicturecloud.infrastructure.recall.PgCloudSegments;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.recall.enabled", havingValue = "true")
public class RecallSweepConfiguration {
    @Bean(initMethod = "start", destroyMethod = "close")
    CloudSegmentSweeper cloudSegmentSweeper(RecallConfiguration.Enabled.RecallIndexStore store,
                                             AssetRepository assets, RecallIndex index) {
        return new CloudSegmentSweeper(new PgCloudSegments(store.pool()), assets, index);
    }
}
