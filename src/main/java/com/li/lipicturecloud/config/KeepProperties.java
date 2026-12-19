package com.li.lipicturecloud.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("app.recall")
public record KeepProperties(@DefaultValue("300") int keepDailyLimit,
                             @DefaultValue("0.55") double keepMinScore,
                             @DefaultValue("3") int keepMaxResults,
                             @DefaultValue("50") int keepRebuildLimit) {
    public KeepProperties {
        if (keepDailyLimit < 0 || keepRebuildLimit < 0 || keepMaxResults < 1
                || !Double.isFinite(keepMinScore) || keepMinScore < 0 || keepMinScore > 1)
            throw new IllegalArgumentException("Invalid keep configuration");
    }
}
