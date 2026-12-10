package com.li.lipicturecloud.infrastructure.cache;

import cn.hutool.core.util.RandomUtil;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

@Component
@Slf4j
@RequiredArgsConstructor
public class PictureListCache {
    private static final String LIST_VERSION_KEY = "lipicturecloud:listPictureVOByPage:version";

    private final StringRedisTemplate redis;
    private final Cache<String, String> localCache = Caffeine.newBuilder()
            .initialCapacity(1024)
            .maximumSize(10000L)
            .expireAfterWrite(5L, TimeUnit.MINUTES)
            .build();

    public void invalidate() {
        try {
            redis.opsForValue().increment(LIST_VERSION_KEY);
        } catch (RuntimeException ex) {
            log.warn("Redis 图片列表版本更新失败，已清理本地缓存", ex);
        } finally {
            localCache.invalidateAll();
        }
    }

    public String version() {
        try {
            return redis.opsForValue().get(LIST_VERSION_KEY);
        } catch (RuntimeException ex) {
            log.warn("Redis 图片列表版本读取失败，直接查询数据库", ex);
            return null;
        }
    }

    public String read(String cacheKey) {
        String cached = localCache.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }
        String json = redis.opsForValue().get(cacheKey);
        if (json != null) {
            localCache.put(cacheKey, json);
        }
        return json;
    }

    public void write(String cacheKey, String json) {
        int ttlSeconds = 300 + RandomUtil.randomInt(0, 300);
        try {
            redis.opsForValue().set(cacheKey, json, ttlSeconds, TimeUnit.SECONDS);
        } catch (RuntimeException ex) {
            log.warn("Redis 写入失败，仅缓存到本地: {}", ex.getMessage());
        }
        localCache.put(cacheKey, json);
    }
}
