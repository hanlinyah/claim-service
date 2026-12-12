package com.example.claim.claim;

import com.example.claim.audit.ClaimAudit;
import com.example.claim.audit.ClaimAuditAction;
import com.example.claim.audit.ClaimAuditRepository;
import com.example.claim.support.MySqlTestcontainers;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ImportTestcontainers(MySqlTestcontainers.class)
@Transactional
class ClaimAuditIntegrationTest {

    private static final String CREATE_BODY = """
            {"policyNo":"P-AUDIT","claimantName":"稽核測試","claimAmount":100.00}
            """;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ClaimAuditRepository claimAuditRepository;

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

    @Test
    void changeStatus_writesAudit_withActorFromHeader() throws Exception {
        long id = createClaim();

        mockMvc.perform(patch("/api/v1/claims/{id}/status", id)
                        .header("X-Actor", "adjuster-007")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"UNDER_REVIEW\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk());

        List<ClaimAudit> audits = claimAuditRepository.findByClaimIdOrderByIdAsc(id);
        assertThat(audits).hasSize(1);
        ClaimAudit audit = audits.get(0);
        assertThat(audit.getAction()).isEqualTo(ClaimAuditAction.STATUS_CHANGED);
        assertThat(audit.getFromStatus()).isEqualTo(ClaimStatus.SUBMITTED);
        assertThat(audit.getToStatus()).isEqualTo(ClaimStatus.UNDER_REVIEW);
        assertThat(audit.getActor()).isEqualTo("adjuster-007");
    }

    @Test
    void assign_writesAudit_withAssigneeAndActor() throws Exception {
        long id = createClaim();

        mockMvc.perform(post("/api/v1/claims/{id}/assign", id)
                        .header("X-Actor", "supervisor-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"adjuster-001\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk());

        List<ClaimAudit> audits = claimAuditRepository.findByClaimIdOrderByIdAsc(id);
        assertThat(audits).hasSize(1);
        ClaimAudit audit = audits.get(0);
        assertThat(audit.getAction()).isEqualTo(ClaimAuditAction.ASSIGNED);
        assertThat(audit.getAssignee()).isEqualTo("adjuster-001");
        assertThat(audit.getActor()).isEqualTo("supervisor-01");
    }

    @Test
    void failedTransition_writesNoAudit() throws Exception {
        long id = createClaim();

        mockMvc.perform(patch("/api/v1/claims/{id}/status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"PAID\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isConflict());

        assertThat(claimAuditRepository.countByClaimId(id)).isZero();
    }

    @Test
    void missingActorHeader_defaultsToSystem() throws Exception {
        long id = createClaim();

        mockMvc.perform(patch("/api/v1/claims/{id}/status", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"UNDER_REVIEW\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk());

        assertThat(claimAuditRepository.findByClaimIdOrderByIdAsc(id).get(0).getActor())
                .isEqualTo("system");
    }
}