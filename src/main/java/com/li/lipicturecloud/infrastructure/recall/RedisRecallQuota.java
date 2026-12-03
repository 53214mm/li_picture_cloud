package com.li.lipicturecloud.infrastructure.recall;

import com.li.lipicturecloud.application.recall.RecallQuota;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

public class RedisRecallQuota implements RecallQuota {
    private static final DefaultRedisScript<Long> ACQUIRE = new DefaultRedisScript<>("""
            local used = tonumber(redis.call('GET', KEYS[1]) or '0')
            if used >= tonumber(ARGV[1]) then return 0 end
            if redis.call('INCR', KEYS[1]) == 1 then redis.call('EXPIRE', KEYS[1], 172800) end
            return 1
            """, Long.class);
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>("""
            local used = tonumber(redis.call('GET', KEYS[1]) or '0')
            if used > 0 then return redis.call('DECR', KEYS[1]) end
            return 0
            """, Long.class);
    private final StringRedisTemplate redis;
    private final Clock clock;
    private final int understandLimit;
    private final int searchLimit;

    public RedisRecallQuota(StringRedisTemplate redis, Clock clock, int understandLimit, int searchLimit) {
        this.redis=redis; this.clock=clock; this.understandLimit=understandLimit; this.searchLimit=searchLimit;
    }

    @Override public RecallQuota forCurrentDay() {
        return new RedisRecallQuota(redis, Clock.fixed(clock.instant(), ZoneId.of("Asia/Shanghai")), understandLimit, searchLimit);
    }

    @Override public boolean tryAcquire(Kind kind,long userId) {
        int limit=kind == Kind.UNDERSTAND ? understandLimit : searchLimit;
        return Long.valueOf(1).equals(redis.execute(ACQUIRE,List.of(key(kind, userId)),Integer.toString(limit)));
    }

    @Override
    public void release(Kind kind, long userId) {
        redis.execute(RELEASE, List.of(key(kind, userId)));
    }

    private String key(Kind kind, long userId) {
        String day = clock.instant().atZone(ZoneId.of("Asia/Shanghai")).toLocalDate()
                .format(DateTimeFormatter.BASIC_ISO_DATE);
        return "recall:quota:" + kind + ":" + userId + ":" + day;
    }
}
