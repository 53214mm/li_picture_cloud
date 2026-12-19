package com.li.lipicturecloud.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.application.device.DeviceAssetIngestService;
import com.li.lipicturecloud.application.device.DeviceAssetDeletionService;
import com.li.lipicturecloud.application.device.DeviceCleanupJob;
import com.li.lipicturecloud.infrastructure.persistence.device.PgDeviceIndexSweeper;
import org.springframework.jdbc.core.JdbcTemplate;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionTemplate;
import com.li.lipicturecloud.application.device.DeviceIngestGate;
import com.li.lipicturecloud.application.device.DevicePairingService;
import com.li.lipicturecloud.application.device.PairingStore;
import com.li.lipicturecloud.domain.device.DeviceRepository;
import com.li.lipicturecloud.infrastructure.device.RedisPairingStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.StringRedisTemplate;
import java.time.Clock;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.device.enabled", havingValue = "true")
@EnableConfigurationProperties(DeviceProperties.class)
public class DeviceConfiguration {
    @Bean(initMethod = "start", destroyMethod = "close")
    @ConditionalOnProperty(name = "app.recall.enabled", havingValue = "true")
    DeviceCleanupJob deviceCleanupJob(DeviceRepository devices, AssetRepository assets,
            DeviceAssetDeletionService deletion, RecallIndex index,
            RecallConfiguration.Enabled.RecallIndexStore store, Clock clock) {
        return new DeviceCleanupJob(devices, assets, deletion, index,
                new PgDeviceIndexSweeper(new JdbcTemplate(store.pool())), clock);
    }

    @Bean DeviceSourceLookup.Detailed deviceSourceLookup(DeviceRepository devices) {
        return new DeviceSourceLookup.Detailed() {
            @Override public Set<Long> liveSources(Collection<Long> ids) {
                return devices.liveSources(ids);
            }

            @Override public Map<Long,DeviceSourceView> describe(long userId, Collection<Long> ids) {
                return devices.describeSources(userId, ids).stream().collect(Collectors.toUnmodifiableMap(
                        DeviceRepository.SourceDevice::sourceId,
                        row -> new DeviceSourceView(row.sourceId(), row.deviceId(), row.name(), row.status().name())));
            }
        };
    }

    @Bean DeviceAssetDeletionService deviceAssetDeletionService(DeviceRepository devices, AssetRepository assets,
            ObjectProvider<RecallIndex> index) {
        return new DeviceAssetDeletionService(devices, assets, required(index));
    }

    @Bean DeviceAssetIngestService deviceAssetIngestService(DeviceRepository devices, AssetRepository assets,
            ObjectProvider<UnderstandingModel> model, ObjectProvider<RecallEmbedder> embedder,
            ObjectProvider<RecallIndex> index, ObjectProvider<RecallQuota> quota, ObjectProvider<ModelUsageService> usage,
            Clock clock, TransactionTemplate transactions, DeviceProperties properties, RecallProperties recall) {
        return new DeviceAssetIngestService(devices, assets, required(model), required(embedder), required(index),
                required(quota), required(usage), clock, transactions, properties.maxBodyBytes(), recall.understandModel());
    }

    private static <T> T required(ObjectProvider<T> provider) {
        return provider.getIfAvailable(() -> {
            throw new IllegalStateException("app.device.enabled 需要 app.recall.enabled=true");
        });
    }

    @Bean FilterRegistrationBean<DeviceIngestGate> deviceIngestGate(DeviceProperties properties, ObjectMapper json) {
        var registration = new FilterRegistrationBean<>(new DeviceIngestGate(properties, json));
        registration.addUrlPatterns("/device/assets");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    @Bean PairingStore pairingStore(StringRedisTemplate redis, ObjectMapper json) {
        return new RedisPairingStore(redis, json, "device:pairing:");
    }

    @Bean DevicePairingService devicePairingService(PairingStore store, DeviceRepository devices,
                                                    Clock clock, DeviceProperties properties) {
        return new DevicePairingService(store, devices, clock, properties.pairingTtl());
    }
}
