package com.li.lipicturecloud.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import java.time.Duration;

@ConfigurationProperties("app.device")
public record DeviceProperties(boolean enabled,
                               @DefaultValue("10m") Duration pairingTtl,
                               @DefaultValue("2") int ingestConcurrency,
                               @DefaultValue("2097152") int maxBodyBytes) {}
