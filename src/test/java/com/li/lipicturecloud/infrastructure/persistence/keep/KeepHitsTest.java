package com.li.lipicturecloud.infrastructure.persistence.keep;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.keep.KeepHits;
import com.li.lipicturecloud.application.keep.KeepHits.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="KEEP_IT_REDIS_PORT",matches="[1-9][0-9]{4}")
class KeepHitsTest {
    static LettuceConnectionFactory factory;
    static KeepHits cache;
    final String id=UUID.randomUUID().toString();
    @BeforeAll static void start() {
        factory=new LettuceConnectionFactory("127.0.0.1",Integer.parseInt(System.getenv("KEEP_IT_REDIS_PORT")));
        factory.afterPropertiesSet();
        cache=new RedisKeepHits(new StringRedisTemplate(factory),new ObjectMapper().findAndRegisterModules());
    }
    @AfterAll static void close() { factory.destroy(); }
    Hits data() { return new Hits(id,9,new float[]{1},Set.of("sample"),List.of(new Match(1,2,3,4)),null,true,null,0); }
    @Test void lateSaveCannotOverwriteStaleMark() {
        var a=cache.begin(id,9).orElseThrow();
        assertThat(cache.save(data(),a)).isTrue();
        var next=cache.begin(id,9).orElseThrow();
        assertThat(next.hits().matches()).containsExactly(new Match(1,2,3,4));
        cache.markStale(id);
        assertThat(cache.save(data(),next)).isFalse();
        var stale=cache.begin(id,9).orElseThrow();
        assertThat(stale.stale()).isTrue();
        assertThat(stale.hits().vector()).containsExactly(1);
        assertThat(cache.save(data(),stale)).isTrue();
        assertThat(cache.begin(id,9).orElseThrow().stale()).isFalse();
    }
    @Test void othersGetNothing() {
        var a=cache.begin(id,9).orElseThrow();
        assertThat(cache.save(data(),a)).isTrue();
        assertThat(cache.begin(id,8)).isEmpty();
    }
    @Test void slowSaveCannotRewindSameGeneration() {
        var a=cache.begin(id,9).orElseThrow();
        var b=cache.begin(id,9).orElseThrow();
        assertThat(cache.save(data(),a)).isTrue();
        assertThat(cache.save(data(),b)).isFalse();
    }

    @Test void incompleteProgressRoundTripsWithoutPrivateText() {
        var before = cache.begin(id,9).orElseThrow();
        var checked = new com.li.lipicturecloud.application.keep.KeepIndex.Hit(120, 8, .7543219876543);
        var initial = data();
        var retry = java.time.Instant.parse("2026-12-19T13:00:05Z");
        var partial = new Hits(id,9,initial.vector(),initial.terms(),initial.matches(),checked,false,retry,5,true,1);
        assertThat(cache.save(partial,before)).isTrue();
        var resumed = cache.begin(id,9).orElseThrow();
        assertThat(resumed.hits()).usingRecursiveComparison().isEqualTo(partial);
        assertThat(resumed.hits().needsRefresh()).isTrue();
        assertThat(resumed.hits().fallbackCount()).isOne();
        var redis = new StringRedisTemplate(factory);
        String payload = (String) redis.opsForHash().get("recall:keep:hits:{" + id + "}", "data");
        assertThat(payload).doesNotContain("queryText","note","keptAt");
        assertThat(cache.save(initial,before)).isFalse();
        assertThat(cache.begin(id,9).orElseThrow().hits().after()).isEqualTo(checked);
    }

    @Test void legacyPayloadHasNoProvisionalMatches() throws Exception {
        var redis = new StringRedisTemplate(factory);
        var key = "recall:keep:hits:{" + id + "}";
        var json = new ObjectMapper().findAndRegisterModules();
        var old = json.valueToTree(data());
        ((com.fasterxml.jackson.databind.node.ObjectNode) old).remove(List.of("needsRefresh", "fallbackCount"));
        assertThat(cache.save(data(),cache.begin(id,9).orElseThrow())).isTrue();
        redis.opsForHash().put(key, "data", json.writeValueAsString(old));
        var read = cache.begin(id,9).orElseThrow().hits();
        assertThat(read.matches()).containsExactlyElementsOf(data().matches());
        assertThat(read.fallbackCount()).isZero();
        assertThat(read.needsRefresh()).isFalse();
    }
}
