package com.li.lipicturecloud.infrastructure.persistence.keep;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.keep.KeepHits;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import java.util.*;

@RequiredArgsConstructor
public class RedisKeepHits implements KeepHits {
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    // Keep revision alive with the generation, even if the 30 minute payload expires.
    private static final DefaultRedisScript<List> BEGIN=new DefaultRedisScript<>("""
            local owner=redis.call('HGET',KEYS[1],'owner')
            if owner and owner~=ARGV[1] then return {} end
            local gen=redis.call('HGET',KEYS[1],'gen') or '0'
            local rev=redis.call('HGET',KEYS[1],'rev') or '0'
            return {gen,rev,redis.call('HGET',KEYS[2],'gen') or '0',redis.call('HGET',KEYS[2],'data') or ''}
            """,List.class);
    private static final DefaultRedisScript<Long> SAVE=new DefaultRedisScript<>("""
            local owner=redis.call('HGET',KEYS[1],'owner')
            if owner and owner~=ARGV[1] then return 0 end
            if (redis.call('HGET',KEYS[1],'gen') or '0')~=ARGV[2] then return 0 end
            if (redis.call('HGET',KEYS[1],'rev') or '0')~=ARGV[3] then return 0 end
            redis.call('HSET',KEYS[1],'owner',ARGV[1])
            redis.call('HINCRBY',KEYS[1],'rev',1)
            redis.call('EXPIRE',KEYS[1],3600)
            redis.call('HSET',KEYS[2],'gen',ARGV[2],'data',ARGV[4])
            redis.call('EXPIRE',KEYS[2],1800)
            return 1
            """,Long.class);
    private static final DefaultRedisScript<Long> STALE=new DefaultRedisScript<>("""
            redis.call('HINCRBY',KEYS[1],'gen',1)
            return redis.call('EXPIRE',KEYS[1],3600)
            """,Long.class);

    private List<String> keys(String id) {
        return List.of("recall:keep:gen:{"+id+"}","recall:keep:hits:{"+id+"}");
    }

    @Override public Optional<Snapshot> begin(String id,long userId) {
        var fields=Objects.requireNonNull(redis.execute(BEGIN,keys(id),Long.toString(userId)));
        if (fields.isEmpty()) return Optional.empty();
        try {
            String payload=(String)fields.get(3);
            Hits hits=payload.isEmpty()?null:json.readValue(payload,Hits.class);
            if (hits!=null && (hits.userId()!=userId || !id.equals(hits.searchId()))) return Optional.empty();
            return Optional.of(new Snapshot(Long.parseLong((String)fields.get(0)), Long.parseLong((String)fields.get(1)),
                    !fields.get(0).equals(fields.get(2)),hits));
        } catch (JsonProcessingException e) { throw new IllegalStateException("Invalid hit cache"); }
    }

    @Override public boolean save(Hits hits,Snapshot read) {
        try {
            return Long.valueOf(1).equals(redis.execute(SAVE,keys(hits.searchId()),Long.toString(hits.userId()),
                    Long.toString(read.generation()),Long.toString(read.revision()),json.writeValueAsString(hits)));
        } catch (JsonProcessingException e) { throw new IllegalStateException("Cannot encode hit cache"); }
    }
    @Override public void markStale(String id) { redis.execute(STALE,keys(id)); }
}
