package com.li.lipicturecloud.infrastructure.recall;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.recall.*;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import java.time.Duration;
import java.util.Optional;

@RequiredArgsConstructor
public class RedisRecallSearchStore implements RecallSearchStore {
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    @Override public void save(RecallSearch s) {
        try { redis.opsForValue().set("recall:search:"+s.id(),json.writeValueAsString(s),Duration.ofMinutes(30)); }
        catch(JsonProcessingException e) {throw new IllegalStateException("SEARCH_STORE_WRITE");}
    }
    @Override public Optional<RecallSearch> find(String id) {
        String value=redis.opsForValue().get("recall:search:"+id);
        if(value==null) return Optional.empty();
        try {return Optional.of(json.readValue(value,RecallSearch.class));}
        catch(JsonProcessingException e) {throw new IllegalStateException("SEARCH_STORE_READ");}
    }
}
