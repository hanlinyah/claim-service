package com.example.claim.cache;

import com.example.claim.claim.ClaimNotFoundException;
import com.example.claim.claim.ClaimService;
import com.example.claim.claim.dto.ClaimResponse;
import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class ClaimCacheService {

    private static final Logger log = LoggerFactory.getLogger(ClaimCacheService.class);

    private static final String KEY_PREFIX = "claim:v1:";
    private static final String NULL_SENTINEL = "__NULL__";
    private static final Duration TTL = Duration.ofMinutes(5);
    private static final Duration NULL_TTL = Duration.ofSeconds(30);
    private static final int TTL_JITTER_SECONDS = 60;

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final ClaimService claimService;
    private final MeterRegistry meterRegistry;

    public ClaimCacheService(StringRedisTemplate redis,
                             ObjectMapper objectMapper,
                             ClaimService claimService,
                             MeterRegistry meterRegistry) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.claimService = claimService;
        this.meterRegistry = meterRegistry;
    }

    public ClaimResponse getById(Long id) {
        String key = KEY_PREFIX + id;

        String cached;
        try {
            cached = redis.opsForValue().get(key);
        } catch (DataAccessException ex) {
            countCache("redis_error", id);
            
            log.warn("redis get failed; fallback to db: claimId={}, error={}", id, ex.getMessage());
            return claimService.getById(id);
        }

        if (NULL_SENTINEL.equals(cached)) {
            countCache("null_hit", id);
            throw new ClaimNotFoundException(id);
        }

        if (cached != null) {
            ClaimResponse fromCache = deserialize(cached, key, id);
            if (fromCache != null) {
                countCache("hit", id);
                return fromCache;
            }
        }

        countCache("miss", id);

        ClaimResponse response;
        try {
            response = claimService.getById(id);
        } catch (ClaimNotFoundException ex) {
            setQuietly(key, NULL_SENTINEL, NULL_TTL, id);
            throw ex;
        }

        String json = serialize(response, id);
        if (json != null) {
            setQuietly(key, json, ttlWithJitter(), id);
        }
        return response;
    }

    private ClaimResponse deserialize(String json, String key, Long id) {
        try {
            return objectMapper.readValue(json, ClaimResponse.class);
        } catch (JacksonException ex) {
            log.warn("corrupt cache entry; evict: claimId={}", id);
            deleteQuietly(key, id);
            
            return null;
        }
    }

    private String serialize(ClaimResponse response, Long id) {
        try {
            return objectMapper.writeValueAsString(response);
        } catch (JacksonException ex) {
            log.warn("failed to serialize claim for cache: claimId={}", id);
            return null;
        }
    }

    private void setQuietly(String key, String value, Duration ttl, Long id) {
        try {
            redis.opsForValue().set(key, value, ttl);
        } catch (DataAccessException ex) {
            log.warn("redis set failed: claimId={}, error={}", id, ex.getMessage());
        }
    }

    private void deleteQuietly(String key, Long id) {
        try {
            redis.delete(key);
        } catch (DataAccessException ex) {
            log.warn("redis delete failed: claimId={}, error={}", id, ex.getMessage());
        }
    }

    private Duration ttlWithJitter() {
        return TTL.plusSeconds(ThreadLocalRandom.current().nextInt(TTL_JITTER_SECONDS + 1));
    }

    private void countCache(String result, Long id) {
        meterRegistry.counter("claim.cache.requests", "result", result).increment();
        log.debug("claim cache {}: claimId={}", result, id);
    }
    
    public void evict(Long id) {
        deleteQuietly(KEY_PREFIX + id, id);
        log.debug("claim cache evicted: claimId={}", id);
    }
}