package com.li.lipicturecloud.infrastructure.device;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.domain.device.Pairing;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "REDIS_PASSWORD", matches = ".+")
class RedisPairingStoreTest {
    static LettuceConnectionFactory factory;
    static StringRedisTemplate redis;
    final String prefix = "device:test:" + UUID.randomUUID() + ":";
    final String id = UUID.randomUUID().toString();
    final Pairing pairing = new Pairing("ABCD2345", "a".repeat(64), "test", Instant.now(), null);
    RedisPairingStore store;

    @BeforeAll static void connect() {
        var config = new RedisStandaloneConfiguration("127.0.0.1", 6379);
        config.setPassword(System.getenv("REDIS_PASSWORD"));
        factory = new LettuceConnectionFactory(config);
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
    }

    @AfterAll static void close() { factory.destroy(); }

    @BeforeEach void save() {
        store = new RedisPairingStore(redis, new ObjectMapper().findAndRegisterModules(), prefix);
        assertThat(store.save(id, pairing, Duration.ofSeconds(600))).isTrue();
    }

    @Test void savedPairingExpires() {
        assertThat(redis.getExpire(prefix + id)).isBetween(590L, 600L);
        assertThat(redis.getExpire(prefix + "code:" + pairing.userCode())).isBetween(590L, 600L);
    }

    private void race(BooleanSupplier operation) throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new CyclicBarrier(2);
            Callable<Boolean> task = () -> { start.await(3, TimeUnit.SECONDS); return operation.getAsBoolean(); };
            var one = pool.submit(task);
            var two = pool.submit(task);
            assertThat(one.get(5, TimeUnit.SECONDS)).isNotEqualTo(two.get(5, TimeUnit.SECONDS));
        }
    }

    @Test void consumeSucceedsExactlyOnce() throws Exception { race(() -> store.consume(id)); }

    @Test void approvalIsAtomicAndPreservesLargeIds() throws Exception {
        long user = 9007199254740993L;
        race(() -> store.approve(id, pairing, user));
        assertThat(store.find(id).orElseThrow().approvedUserId()).isEqualTo(user);
        assertThat(redis.getExpire(prefix + id)).isBetween(590L, 600L);
    }

    @Test void codeIndexPointsToPairing() {
        assertThat(store.idByCode(pairing.userCode())).contains(id);
        assertThat(store.save("another", pairing, Duration.ofMinutes(10))).isFalse();
        assertThat(store.find(id)).contains(pairing);
    }

    @Test void ipLimitExpires() {
        for (int i=0; i<20; i++) assertThat(store.allowCreate("local")).isTrue();
        assertThat(store.allowCreate("local")).isFalse();
        assertThat(redis.getExpire(prefix + "ip:local")).isBetween(3590L, 3600L);
    }

    @AfterEach void cleanup() {
        redis.delete(java.util.List.of(prefix + id, prefix + "code:" + pairing.userCode(), prefix + "ip:local"));
    }
}
