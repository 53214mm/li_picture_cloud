package com.li.lipicturecloud.infrastructure.recall;

import com.li.lipicturecloud.application.recall.RecallQuota;


import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfSystemProperty(named = "redis.integration.enabled", matches = "true")
class RedisRecallQuotaTest {

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate redis;


    @BeforeAll
    static void setUpRedis() {
        String host = System.getProperty("redis.host", "127.0.0.1");
        int port = Integer.parseInt(System.getProperty("redis.port", "6379"));
        RedisStandaloneConfiguration configuration = new RedisStandaloneConfiguration(host, port);
        String password = System.getProperty("redis.password", "");
        if (!password.isBlank()) {
            configuration.setPassword(password);
        }
        connectionFactory = new LettuceConnectionFactory(configuration);
        connectionFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(connectionFactory);
        redis.afterPropertiesSet();

    }

    @AfterAll static void close() { connectionFactory.destroy(); }

    @Test void limitIsAtomicAndResetsAtShanghaiMidnight() {
        long user = java.util.UUID.randomUUID().getMostSignificantBits();
        Clock clock=Clock.fixed(Instant.parse("2030-01-01T15:59:59Z"),ZoneOffset.UTC);
        var quota=new RedisRecallQuota(redis,clock,3,2);
        try {
            assertThat(java.util.stream.IntStream.range(0,8).parallel()
                    .filter(i -> quota.tryAcquire(RecallQuota.Kind.SEARCH,user)).count()).isEqualTo(2);
            assertThat(quota.tryAcquire(RecallQuota.Kind.UNDERSTAND,user)).isTrue();
            assertThat(new RedisRecallQuota(redis,Clock.offset(clock,Duration.ofSeconds(1)),3,2)
                    .tryAcquire(RecallQuota.Kind.SEARCH,user)).isTrue();
        } finally {
            for(String day : java.util.List.of("20300101","20300102"))
                for (var kind : RecallQuota.Kind.values()) redis.delete("recall:quota:"+kind+":"+user+":"+day);
        }
    }
}
