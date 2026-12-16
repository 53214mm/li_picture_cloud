package com.li.lipicturecloud.config;

import com.fasterxml.jackson.databind.ObjectMapper;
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

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.device.enabled", havingValue = "true")
@EnableConfigurationProperties(DeviceProperties.class)
public class DeviceConfiguration {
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
