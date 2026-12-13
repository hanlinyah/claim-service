package com.example.claim.cache;

import com.example.claim.claim.Claim;
import com.example.claim.claim.ClaimRepository;
import com.example.claim.claim.ClaimService;
import com.example.claim.claim.ClaimStatus;
import com.example.claim.support.MySqlTestcontainers;
import com.example.claim.support.RedisTestcontainers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ImportTestcontainers({MySqlTestcontainers.class, RedisTestcontainers.class})
class ClaimCacheInvalidationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ClaimRepository claimRepository;

    @Autowired
    private ClaimService claimService;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private long createClaim() {
        Claim claim = claimRepository.saveAndFlush(new Claim(
                "CLM-INV-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                "P-INV", "失效測試", new BigDecimal("100.00")));
        return claim.getId();
    }

    private String key(long id) {
        return "claim:v1:" + id;
    }

    private void warmUpCache(long id) throws Exception {
        mockMvc.perform(get("/api/v1/claims/{id}", id)).andExpect(status().isOk());
        assertThat(redis.hasKey(key(id))).isTrue();
    }

    @Test
    void changeStatus_evictsCache_andNextReadSeesNewStatus() throws Exception {
        long id = createClaim();
        warmUpCache(id);

        mockMvc.perform(patch("/api/v1/claims/{id}/status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"UNDER_REVIEW\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk());

        assertThat(redis.hasKey(key(id))).isFalse();

        mockMvc.perform(get("/api/v1/claims/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UNDER_REVIEW"));

        assertThat(redis.opsForValue().get(key(id))).contains("UNDER_REVIEW");
    }

    @Test
    void assign_evictsCache_andNextReadSeesAssignee() throws Exception {
        long id = createClaim();
        warmUpCache(id);

        mockMvc.perform(post("/api/v1/claims/{id}/assign", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"adjuster-001\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk());

        assertThat(redis.hasKey(key(id))).isFalse();

        mockMvc.perform(get("/api/v1/claims/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assignee").value("adjuster-001"));
    }

    @Test
    void failedTransition_keepsCacheEntry() throws Exception {
        long id = createClaim();
        warmUpCache(id);

        mockMvc.perform(patch("/api/v1/claims/{id}/status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"PAID\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isConflict());

        assertThat(redis.hasKey(key(id))).isTrue();
        assertThat(redis.opsForValue().get(key(id))).contains("SUBMITTED");
    }

    @Test
    void rolledBackTransaction_doesNotEvict() throws Exception {
        long id = createClaim();
        warmUpCache(id);

        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            claimService.changeStatus(id, ClaimStatus.UNDER_REVIEW, "tester");
            throw new IllegalStateException("模擬後續步驟失敗");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(redis.hasKey(key(id))).isTrue();
        assertThat(claimRepository.findById(id).orElseThrow().getStatus())
                .isEqualTo(ClaimStatus.SUBMITTED);
    }
}