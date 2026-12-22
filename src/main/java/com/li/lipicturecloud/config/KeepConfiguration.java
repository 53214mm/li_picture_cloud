package com.li.lipicturecloud.config;

import com.li.lipicturecloud.application.keep.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.device.DesktopCaller;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.device.DeviceRepository;
import com.li.lipicturecloud.domain.keep.KeepRepository;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import com.li.lipicturecloud.mapper.KeepOpMapper;
import jakarta.servlet.Filter;
import com.li.lipicturecloud.controller.KeepPrivacyFilter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import com.li.lipicturecloud.infrastructure.persistence.keep.*;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Duration;
import java.time.Clock;

@Configuration(proxyBeanMethods=false)
@EnableConfigurationProperties(KeepProperties.class)
public class KeepConfiguration {
    @Bean KeepCleanupQueue keepCleanupQueue(JdbcTemplate db,Clock clock) {
        return new MybatisKeepCleanupQueue(db,clock);
    }

    @Bean KeepCascade keepCascade(KeepRepository rows, KeepCleanupQueue queue, ObjectProvider<KeepCleaner> cleaners) {
        return new KeepCascade(rows, queue, cleaners);
    }

    @Configuration(proxyBeanMethods=false)
    @ConditionalOnProperty(name="app.recall.enabled",havingValue="true")
    static class Recall {
        @Bean KeepIndex keepIndex(RecallConfiguration.Enabled.RecallIndexStore store) {
            return new PgKeepIndex(store.pool());
        }

        @Bean KeepAssets keepAssets(AssetRepository assets,RecallScopeResolver scopes,RecallVisibility visibility) {
            return new KeepAssets(assets,scopes,visibility);
        }

        @Bean(initMethod="start",destroyMethod="close")
        KeepRepairJob keepRepairJob(KeepRepository rows, KeepCleanupQueue queue, JdbcTemplate db,
                                    KeepIndex index, RecallEmbedder embedder, PlatformTransactionManager manager,
                                    Clock clock, KeepProperties config) {
            return new KeepRepairJob(rows, queue, new JdbcKeepRepairStore(db), index, embedder,
                    manager, clock, config.keepRebuildLimit(), Duration.ofMinutes(10));
        }

        @Bean(initMethod="start",destroyMethod="close")
        KeepCleaner keepCleaner(KeepRepository rows,KeepCleanupQueue queue,KeepIndex index,
                                PlatformTransactionManager manager,Clock clock) {
            return new KeepCleaner(rows,queue,index,manager,clock);
        }
    }

    @Configuration(proxyBeanMethods=false)
    @ConditionalOnProperty(name={"app.device.enabled","app.recall.enabled"},havingValue="true")
    static class Desktop {
        @Bean DesktopCaller desktopCaller(DeviceRepository devices) { return new DesktopCaller(devices); }
        @Bean KeepHits keepHits(StringRedisTemplate redis,ObjectMapper json) { return new RedisKeepHits(redis,json); }
        @Bean KeepLookup keepLookup(KeepRepository rows, KeepAssets visible, DesktopCaller caller, KeepHits hits,
                                    KeepIndex index, PlatformTransactionManager manager, Clock clock, KeepProperties config) {
            return new KeepLookupService(rows, visible, caller, hits, index, manager, clock, config);
        }
        @Bean KeepOps keepOps(KeepOpMapper mapper,PlatformTransactionManager manager,Clock clock,KeepProperties config) {
            return new MybatisKeepOps(mapper,manager,clock,config.keepDailyLimit());
        }
        @Bean KeepService keepService(KeepRepository rows,AssetRepository assets,KeepAssets visible,DesktopCaller caller,
                                      RecallSearchStore searches,KeepHits hits,KeepOps ops,KeepCleanupQueue queue,
                                      KeepCleaner cleaner,RecallEmbedder embedder,KeepIndex pg,PlatformTransactionManager manager,Clock clock) {
            return new KeepService(rows,assets,visible,caller,searches,hits,ops,queue,cleaner,embedder,pg,manager,clock);
        }

        @Bean FilterRegistrationBean<Filter> keepPrivacyFilter() {
            var bean=new FilterRegistrationBean<Filter>(new KeepPrivacyFilter());
            bean.addUrlPatterns("/recall/keeps/*","/recall/searches/*");
            return bean;
        }
    }
}
