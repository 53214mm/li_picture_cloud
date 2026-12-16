package com.li.lipicturecloud.infrastructure.device;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.device.PairingStore;
import com.li.lipicturecloud.domain.device.Pairing;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

@RequiredArgsConstructor
public class RedisPairingStore implements PairingStore {
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final String prefix;

    private static final DefaultRedisScript<Long> LIMIT = new DefaultRedisScript<>("""
            local n = redis.call('incr', KEYS[1])
            if n == 1 then redis.call('expire', KEYS[1], 3600) end
            return n
            """, Long.class);
    private static final DefaultRedisScript<Long> CREATE = new DefaultRedisScript<>("""
            if redis.call('exists', KEYS[1]) == 1 or redis.call('exists', KEYS[2]) == 1 then return 0 end
            redis.call('setex', KEYS[1], ARGV[1], ARGV[2])
            redis.call('setex', KEYS[2], ARGV[1], ARGV[3])
            return 1
            """, Long.class);
    // Compare the exact JSON. A Lua number cannot represent every snowflake user ID.
    private static final DefaultRedisScript<Long> APPROVE = new DefaultRedisScript<>("""
            if redis.call('get', KEYS[1]) ~= ARGV[1] then return 0 end
            local ttl = redis.call('pttl', KEYS[1])
            if ttl <= 0 then return 0 end
            redis.call('psetex', KEYS[1], ttl, ARGV[2])
            return 1
            """, Long.class);

    @Override public boolean allowCreate(String ip) {
        Long count = redis.execute(LIMIT, List.of(prefix + "ip:" + ip));
        return count != null && count <= 20;
    }

    @Override public boolean save(String id, Pairing value, Duration ttl) {
        return Long.valueOf(1).equals(redis.execute(CREATE,
                List.of(prefix + id, prefix + "code:" + value.userCode()),
                Long.toString(ttl.toSeconds()), encode(value), id));
    }

    @Override public Optional<Pairing> find(String id) {
        var raw = redis.opsForValue().get(prefix + id);
        if (raw == null) return Optional.empty();
        try { return Optional.of(json.readValue(raw, Pairing.class)); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Invalid pairing data"); }
    }

    @Override public Optional<String> idByCode(String code) {
        return Optional.ofNullable(redis.opsForValue().get(prefix + "code:" + code));
    }

    @Override public boolean approve(String id, Pairing expected, long userId) {
        return expected.approvedUserId() == null && Long.valueOf(1).equals(redis.execute(APPROVE,
                List.of(prefix + id), encode(expected), encode(expected.approvedBy(userId))));
    }

    @Override public boolean consume(String id) {
        return Boolean.TRUE.equals(redis.delete(prefix + id));
    }

    private String encode(Pairing value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Pairing encoding failed"); }
    }
}
