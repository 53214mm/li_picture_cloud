package com.li.lipicturecloud.infrastructure.recall;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.recall.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.core.StringRedisTemplate;
import java.time.Instant;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfSystemProperty(named = "redis.integration.enabled", matches = "true")
class RedisRecallSearchStoreTest {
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


    final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    final String id = UUID.randomUUID().toString();
    final String key = "recall:search:" + id;
    final Instant now = Instant.parse("2026-12-01T00:00:00Z");
    final RecallSearch base = new RecallSearch(id, 7, "测试", now, RecallSearch.View.ONE,
            List.of(1L), Map.of(), Map.of(1L, 4L), 0);

    @Test void independentStateAndAtomicStartsExpireAfterHalfAnHour() {
        var store = new RedisRecallSearchStore(redis, json);
        var pick = new PickResult(PickResult.State.DONE, List.of(), "没有找到", now);
        var judge = new JudgeProgress(JudgeProgress.State.RUNNING, 1, 0, 0, List.of(), now);
        store.save(base);
        assertThat(store.tryStart(id,"pick")).isTrue();
        assertThat(store.tryStart(id,"pick")).isFalse();
        assertThat(store.tryStart(id,"judge")).isTrue();
        store.savePick(id,pick);
        store.saveJudge(id,judge);
        assertThat(store.find(id)).contains(base);
        assertThat(store.findPick(id)).contains(pick);
        assertThat(store.findJudge(id)).contains(judge);
        for (String part : List.of("",":pick",":judge",":started:pick",":started:judge"))
            assertThat(redis.getExpire(key+part)).isBetween(1700L,1800L);
    }

    @Test void readsLegacyPickWithoutStartingAnotherModelCall() throws Exception {
        var legacy = json.valueToTree(base);
        var obj = (com.fasterxml.jackson.databind.node.ObjectNode) legacy;
        obj.remove("initialView");
        obj.put("pickState","DONE");
        obj.putArray("picks");
        obj.put("note","没有找到");
        redis.opsForValue().set(key,json.writeValueAsString(obj),java.time.Duration.ofMinutes(30));
        var store = new RedisRecallSearchStore(redis,json);
        assertThat(store.find(id)).contains(base);
        assertThat(store.findPick(id)).contains(new PickResult(PickResult.State.DONE,List.of(),"没有找到",now));
    }
}
