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
    private static final Duration TTL = Duration.ofMinutes(30);

    private String key(String id) { return "recall:search:" + id; }

    @Override public void save(RecallSearch search) { write(key(search.id()), search); }
    @Override public Optional<RecallSearch> find(String id) { return read(key(id), RecallSearch.class); }
    @Override public void savePick(String id, PickResult pick) { write(key(id) + ":pick", pick); }
    @Override public void saveJudge(String id, JudgeProgress judge) { write(key(id) + ":judge", judge); }
    @Override public Optional<JudgeProgress> findJudge(String id) { return read(key(id) + ":judge", JudgeProgress.class); }

    @Override public boolean tryStart(String id, String part) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key(id) + ":started:" + part, "1", TTL));
    }

    @Override public Optional<PickResult> findPick(String id) {
        return read(key(id) + ":pick", PickResult.class).or(() -> read(key(id), LegacyPick.class)
                .filter(old -> old.pickState() != null)
                .map(old -> new PickResult(old.pickState(), old.picks(), old.note(), old.createdAt())));
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    private record LegacyPick(PickResult.State pickState, java.util.List<PickModel.Pick> picks,
                              String note, java.time.Instant createdAt) {}

    private void write(String key, Object value) {
        try { redis.opsForValue().set(key, json.writeValueAsString(value), TTL); }
        catch (JsonProcessingException e) { throw new IllegalStateException("SEARCH_STORE_WRITE"); }
    }

    private <T> Optional<T> read(String key, Class<T> type) {
        String value = redis.opsForValue().get(key);
        if (value == null) return Optional.empty();
        try { return Optional.of(json.readValue(value, type)); }
        catch (JsonProcessingException e) { throw new IllegalStateException("SEARCH_STORE_READ"); }
    }
}
