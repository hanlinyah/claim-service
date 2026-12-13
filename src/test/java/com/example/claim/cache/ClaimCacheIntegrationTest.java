package com.example.claim.cache;

import com.example.claim.claim.Claim;
import com.example.claim.claim.ClaimRepository;
import com.example.claim.support.MySqlTestcontainers;
import com.example.claim.support.RedisTestcontainers;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ImportTestcontainers({MySqlTestcontainers.class, RedisTestcontainers.class})
class ClaimCacheIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private ClaimRepository claimRepository;

    private long createClaim() {
        Claim claim = claimRepository.saveAndFlush(new Claim(
                "CLM-CACHE-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                "P-CACHE", "快取測試", new BigDecimal("100.00")));
        return claim.getId();
    }

    private String key(long id) {
        return "claim:v1:" + id;
    }

    private double countCache(String result) {
        Counter counter = meterRegistry.find("claim.cache.requests")
                .tag("result", result)
                .counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void secondRead_hitsCache() throws Exception {
        long id = createClaim();
        double missBefore = countCache("miss");
        double hitBefore = countCache("hit");

        mockMvc.perform(get("/api/v1/claims/{id}", id)).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/claims/{id}", id)).andExpect(status().isOk());

        assertThat(countCache("miss") - missBefore).isEqualTo(1.0);
        assertThat(countCache("hit") - hitBefore).isEqualTo(1.0);
        assertThat(redis.hasKey(key(id))).isTrue();
        assertThat(redis.getExpire(key(id))).isGreaterThan(0L);
    }

    @Test
    void unknownId_cachesNullSentinel_toPreventPenetration() throws Exception {
        long id = Long.MAX_VALUE;
        redis.delete(key(id));

        mockMvc.perform(get("/api/v1/claims/{id}", id)).andExpect(status().isNotFound());
        double nullHitBefore = countCache("null_hit");

        mockMvc.perform(get("/api/v1/claims/{id}", id)).andExpect(status().isNotFound());

        assertThat(countCache("null_hit") - nullHitBefore).isEqualTo(1.0);
        assertThat(redis.opsForValue().get(key(id))).isEqualTo("__NULL__");
        assertThat(redis.getExpire(key(id))).isBetween(1L, 30L);
    }

    @Test
    void cachedEntry_hasTtlWithinJitterRange() throws Exception {
        long id = createClaim();

        mockMvc.perform(get("/api/v1/claims/{id}", id)).andExpect(status().isOk());

        assertThat(redis.getExpire(key(id))).isBetween(295L, 361L);
    }

    @Test
    void corruptEntry_isEvictedAndReloaded() throws Exception {
        long id = createClaim();
        redis.opsForValue().set(key(id), "{broken-json", Duration.ofMinutes(1));

        mockMvc.perform(get("/api/v1/claims/{id}", id)).andExpect(status().isOk());

        assertThat(redis.opsForValue().get(key(id))).contains("claimNo");
    }
}