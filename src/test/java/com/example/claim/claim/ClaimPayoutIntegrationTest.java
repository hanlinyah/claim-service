package com.example.claim.claim;

import com.example.claim.audit.ClaimAuditRepository;
import com.example.claim.payout.ClaimPayoutRepository;
import com.example.claim.support.MySqlTestcontainers;
import com.example.claim.support.RedisTestcontainers;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ImportTestcontainers({MySqlTestcontainers.class, RedisTestcontainers.class})
class ClaimPayoutIntegrationTest {

    private static final String CREATE_BODY = """
            {"policyNo":"P2026001","claimantName":"王小明","claimAmount":12500.50}
            """;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ClaimRepository claimRepository;

    @Autowired
    private ClaimPayoutRepository payoutRepository;

    @Autowired
    private ClaimAuditRepository auditRepository;

    @Test
    void payout_approvedClaim_returnsPaid_andSameKeyReplaysSameResponse() throws Exception {
        long id = createApprovedClaim();

        MvcResult first = mockMvc.perform(post("/api/v1/claims/{id}/payout", id)
                        .header("Idempotency-Key", "key-001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.claimId").value(id))
                .andExpect(jsonPath("$.data.idempotencyKey").value("key-001"))
                .andExpect(jsonPath("$.data.amount").value(12500.50))
                .andExpect(jsonPath("$.data.payoutStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.data.claimStatus").value("PAID"))
                .andExpect(jsonPath("$.data.claimVersion").value(3))
                .andExpect(jsonPath("$.data.paidAt").isNotEmpty())
                .andReturn();

        String firstJson = first.getResponse().getContentAsString(StandardCharsets.UTF_8);
        Number payoutId = JsonPath.read(firstJson, "$.data.payoutId");
        String paidAt = JsonPath.read(firstJson, "$.data.paidAt");

        MvcResult replay = mockMvc.perform(post("/api/v1/claims/{id}/payout", id)
                        .header("Idempotency-Key", "key-001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.payoutId").value(payoutId.longValue()))
                .andExpect(jsonPath("$.data.claimStatus").value("PAID"))
                .andReturn();

        String replayJson = replay.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<String>read(replayJson, "$.data.paidAt")).isEqualTo(paidAt);

        assertThat(payoutRepository.countByClaimId(id)).isEqualTo(1);
        assertThat(auditRepository.countByClaimId(id)).isEqualTo(3);
        assertThat(claimRepository.findById(id).orElseThrow().getVersion()).isEqualTo(3L);
    }

    @Test
    void payout_withDifferentKey_returns409ClaimAlreadyPaid() throws Exception {
        long id = createApprovedClaim();

        mockMvc.perform(post("/api/v1/claims/{id}/payout", id)
                        .header("Idempotency-Key", "key-001"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/claims/{id}/payout", id)
                        .header("Idempotency-Key", "key-002"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CLAIM_ALREADY_PAID"));

        assertThat(payoutRepository.countByClaimId(id)).isEqualTo(1);
        assertThat(claimRepository.findById(id).orElseThrow().getVersion()).isEqualTo(3L);
    }

    @Test
    void payout_missingKey_returns400InvalidRequest() throws Exception {
        long id = createApprovedClaim();

        mockMvc.perform(post("/api/v1/claims/{id}/payout", id))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void payout_invalidKey_returns400InvalidIdempotencyKey() throws Exception {
        long id = createApprovedClaim();

        mockMvc.perform(post("/api/v1/claims/{id}/payout", id)
                        .header("Idempotency-Key", "   "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IDEMPOTENCY_KEY"));

        mockMvc.perform(post("/api/v1/claims/{id}/payout", id)
                        .header("Idempotency-Key", "a".repeat(65)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IDEMPOTENCY_KEY"));
    }

    @Test
    void payout_notApproved_returns409InvalidStatusTransition() throws Exception {
        long id = createClaim();

        mockMvc.perform(post("/api/v1/claims/{id}/payout", id)
                        .header("Idempotency-Key", "key-001"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATUS_TRANSITION"));

        assertThat(payoutRepository.countByClaimId(id)).isZero();
    }

    @Test
    void payout_unknownClaim_returns404() throws Exception {
        mockMvc.perform(post("/api/v1/claims/{id}/payout", 999_999L)
                        .header("Idempotency-Key", "key-001"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CLAIM_NOT_FOUND"));
    }

    private long createClaim() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/v1/claims")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isCreated())
                .andReturn();

        Number id = JsonPath.read(
                created.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.data.id");
        return id.longValue();
    }

    private long createApprovedClaim() throws Exception {
        long id = createClaim();
        transition(id, "UNDER_REVIEW");
        transition(id, "APPROVED");
        return id;
    }

    private void transition(long id, String next) throws Exception {
        mockMvc.perform(patch("/api/v1/claims/{id}/status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(("{\"status\":\"" + next + "\"}").getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk());
    }
}