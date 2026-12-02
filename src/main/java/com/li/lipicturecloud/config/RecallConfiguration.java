package com.li.lipicturecloud.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.airuntime.ModelUsageService;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.domain.recall.AssetRepository;
import com.li.lipicturecloud.infrastructure.companion.DashScopeTextEmbedder;
import com.li.lipicturecloud.infrastructure.recall.*;
import com.li.lipicturecloud.manager.CosManager;
import com.li.lipicturecloud.mapper.PictureMapper;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;

@Configuration(proxyBeanMethods=false)
@EnableConfigurationProperties(RecallProperties.class)
public class RecallConfiguration {
    @Bean
    @ConditionalOnProperty(name="app.recall.enabled",havingValue="false",matchIfMissing=true)
    RecallAssets disabledRecallAssets() { return new DisabledRecallAssets(); }

    @Configuration(proxyBeanMethods=false)
    @ConditionalOnProperty(name="app.recall.enabled",havingValue="true")
    static class Enabled {
        record RecallIndexStore(HikariDataSource pool) implements AutoCloseable {
            public void close() { pool.close(); }
        }

        @Bean RecallIndexStore recallIndexStore(RecallProperties p, @Value("${pgvector.datasource.url:}") String url,
                @Value("${pgvector.datasource.username:postgres}") String user,
                @Value("${pgvector.datasource.password:}") String password) {
            if (p.apiKey() == null || p.apiKey().isBlank()) throw new IllegalStateException("缺少 DASHSCOPE_API_KEY");
            if (url.isBlank()) throw new IllegalStateException("缺少 pgvector.datasource.url");
            var ds=new HikariDataSource();
            ds.setPoolName("recall-index"); ds.setJdbcUrl(url); ds.setUsername(user); ds.setPassword(password);
            ds.setMaximumPoolSize(5); ds.setConnectionTimeout(3000); ds.setInitializationFailTimeout(30000);
            try { PgRecallSchema.migrate(ds); return new RecallIndexStore(ds); }
            catch (RuntimeException failure) { ds.close(); throw failure; }
        }

        @Bean RecallIndex recallIndex(RecallIndexStore store) { return new PgRecallIndex(new JdbcTemplate(store.pool())); }
        @Bean RecallEmbedder recallEmbedder(RecallProperties p,ObjectMapper json) {
            return DashScopeTextEmbedder.production(json,p.embeddingEndpoint(),p.embeddingModel(),p.apiKey(),
                    p.dimensions(),Duration.ofSeconds(10))::embedAll;
        }
        @Bean UnderstandingModel understandingModel(RecallProperties p,ObjectMapper json) {
            return new DashScopeUnderstandingClient(DashScopeChatCaller.production(json,p.chatEndpoint(),p.apiKey(),
                    p.understandTimeout()),p.understandModel());
        }
        @Bean RecallImageSource recallImageSource(PictureMapper pictures,CosManager cos,CosClientConfig config) {
            return new CosRecallImageSource(pictures,cos,URI.create(config.getHost()));
        }
        @Bean RecallQuota recallQuota(StringRedisTemplate redis,Clock clock,RecallProperties p) {
            return new RedisRecallQuota(redis,clock,p.dailyUnderstandLimit(),p.dailySearchLimit());
        }
        @Bean AssetUnderstandingService assetUnderstandingService(AssetRepository assets,RecallImageSource images,
                UnderstandingModel model,RecallEmbedder embedder,RecallIndex index,RecallQuota quota,
                ModelUsageService usage, Clock clock,RecallProperties p) {
            return new AssetUnderstandingService(assets,images,model,embedder,index,quota,usage,clock,p.understandModel());
        }
        @Bean(destroyMethod="shutdown")
        java.util.concurrent.ExecutorService recallPickExecutor() {
            return new java.util.concurrent.ThreadPoolExecutor(4,4,0,java.util.concurrent.TimeUnit.SECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(32),Thread.ofPlatform().name("recall-pick-",1).factory());
        }
        @Bean RecallSearchStore recallSearchStore(StringRedisTemplate redis,ObjectMapper json) {
            return new RedisRecallSearchStore(redis,json);
        }
        @Bean RecallScopeResolver recallScopeResolver(com.li.lipicturecloud.mapper.SpaceMapper spaces,
                                                     com.li.lipicturecloud.mapper.SpaceUserMapper members) {
            return new MybatisRecallScopeResolver(spaces,members);
        }
        @Bean PickModel recallPicker(RecallProperties p,ObjectMapper json) {
            return new DashScopePickClient(DashScopeChatCaller.production(json,p.chatEndpoint(),p.apiKey(),p.pickTimeout()),
                    p.pickModel());
        }
        @Bean RecallSearchService recallSearchService(RecallScopeResolver scopes,AssetRepository assets,
                RecallIndex index,PictureMapper pictures,RecallQuota quota,RecallEmbedder embedder,PickModel picker,
                RecallSearchStore store,ModelUsageService usage,Clock clock,RecallProperties p,
                @org.springframework.beans.factory.annotation.Qualifier("recallPickExecutor") java.util.concurrent.Executor executor) {
            return new RecallSearchService(scopes,assets,index,pictures,quota,embedder,picker,store,usage,clock,
                    executor,p.pickTimeout(),p.pickModel());
        }
        @Bean RecallAssets recallAssets(AssetRepository assets,RecallIndex index,RecallWorker worker,Clock clock) {
            return new DefaultRecallAssets(assets,index,worker,clock);
        }
        @Bean RecallWorker recallWorker(AssetRepository assets,AssetUnderstandingService service,RecallIndex index,
                Clock clock,RecallProperties p) { return new RecallWorker(assets,service,index,clock,p.workers()); }
    }
}
