package com.example.claim.claim;

import com.example.claim.support.MySqlTestcontainers;
import com.example.claim.support.RedisTestcontainers;
import com.jayway.jsonpath.JsonPath;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ImportTestcontainers({MySqlTestcontainers.class, RedisTestcontainers.class})
@Transactional
class ClaimApiIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    void clearClaimCache() {
        Set<String> keys = redis.keys("claim:v1:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    private static final String CREATE_BODY = """
            {"policyNo":"P2026001","claimantName":"王小明","claimAmount":12500.50}
            """;

    @Test
    void createClaim_returns201_withLocationAndSubmittedStatus() throws Exception {
        mockMvc.perform(post("/api/v1/claims")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.claimNo").isNotEmpty())
                .andExpect(jsonPath("$.data.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.data.claimAmount").value(12500.50))
                .andExpect(jsonPath("$.data.version").value(0))
                .andExpect(jsonPath("$.data.createdAt").isNotEmpty())
                .andExpect(jsonPath("$.data.updatedAt").isNotEmpty());
    }

    @Test
    void createThenGet_returnsSameClaim_andChineseNameSurvivesEncoding() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/v1/claims")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isCreated())
                .andReturn();

        String createdJson = created.getResponse().getContentAsString(StandardCharsets.UTF_8);
        Number id = JsonPath.read(createdJson, "$.data.id");
        String claimNo = JsonPath.read(createdJson, "$.data.claimNo");

        MvcResult fetched = mockMvc.perform(get("/api/v1/claims/{id}", id.longValue()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.claimNo").value(claimNo))
                .andReturn();

        String fetchedJson = fetched.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<String>read(fetchedJson, "$.data.claimantName")).isEqualTo("王小明");
    }

    @Test
    void getUnknownId_returns404_withClaimNotFoundCode() throws Exception {
        mockMvc.perform(get("/api/v1/claims/{id}", 999_999L))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CLAIM_NOT_FOUND"));
    }

    @Test
    void createWithNegativeAmount_returns400_withValidationFailed() throws Exception {
        String body = """
                {"policyNo":"P2026002","claimantName":"陳大文","claimAmount":-5}
                """;

        mockMvc.perform(post("/api/v1/claims")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("claimAmount")));
    }

    @Test
    void createWithMalformedJson_returns400_notServerError() throws Exception {
        mockMvc.perform(post("/api/v1/claims")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"policyNo\":".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }
    @Test
    void search_returnsPagedContent_newestFirst() throws Exception {
        for (int i = 1; i <= 3; i++) {
            String body = """
                    {"policyNo":"P-PAGE-%d","claimantName":"分頁測試","claimAmount":100.00}
                    """.formatted(i);
            mockMvc.perform(post("/api/v1/claims")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body.getBytes(StandardCharsets.UTF_8)))
                    .andExpect(status().isCreated());
        }

        mockMvc.perform(get("/api/v1/claims")
                        .param("page", "0")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.length()").value(2))
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(2))
                .andExpect(jsonPath("$.data.totalElements")
                        .value(org.hamcrest.Matchers.greaterThanOrEqualTo(3)))
                .andExpect(jsonPath("$.data.hasNext").value(true));
    }

    @Test
    void search_filtersByStatus() throws Exception {
        mockMvc.perform(get("/api/v1/claims")
                        .param("status", "SUBMITTED")
                        .param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[*].status")
                        .value(org.hamcrest.Matchers.everyItem(
                                org.hamcrest.Matchers.is("SUBMITTED"))));
    }

    @Test
    void search_clampsOversizedPageSize() throws Exception {
        mockMvc.perform(get("/api/v1/claims").param("size", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.size").value(100));
    }

    @Test
    void search_withUnknownStatus_returns400() throws Exception {
        mockMvc.perform(get("/api/v1/claims").param("status", "FOO"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }
    @Test
    void changeStatus_returns200_andIncrementsVersion() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/v1/claims")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isCreated())
                .andReturn();

        Number id = JsonPath.read(
                created.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.data.id");

        mockMvc.perform(patch("/api/v1/claims/{id}/status", id.longValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"UNDER_REVIEW\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UNDER_REVIEW"))
                .andExpect(jsonPath("$.data.version").value(1));
    }

    @Test
    void changeStatus_illegalTransition_returns409() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/v1/claims")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CREATE_BODY.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isCreated())
                .andReturn();

        Number id = JsonPath.read(
                created.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.data.id");

        mockMvc.perform(patch("/api/v1/claims/{id}/status", id.longValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"PAID\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATUS_TRANSITION"));
    }

    @Test
    void changeStatus_unknownId_returns404() throws Exception {
        mockMvc.perform(patch("/api/v1/claims/{id}/status", 999_999L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"UNDER_REVIEW\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CLAIM_NOT_FOUND"));
    }

    @Test
    void changeStatus_unknownStatus_returns400() throws Exception {
        mockMvc.perform(patch("/api/v1/claims/{id}/status", 1L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CANCELLED\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isBadRequest());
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

    @Test
    void assign_returns200_withAssignee_andKeepsSubmittedStatus() throws Exception {
        long id = createClaim();

        mockMvc.perform(post("/api/v1/claims/{id}/assign", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"adjuster-001\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assignee").value("adjuster-001"))
                .andExpect(jsonPath("$.data.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.data.version").value(1));
    }

    @Test
    void assignTwice_returns409_withAlreadyAssignedCode() throws Exception {
        long id = createClaim();
        String first = "{\"assignee\":\"adjuster-001\"}";

        mockMvc.perform(post("/api/v1/claims/{id}/assign", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(first.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/claims/{id}/assign", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"adjuster-002\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CLAIM_ALREADY_ASSIGNED"));
    }

    @Test
    void assignPaidClaim_returns409_withNotAssignableCode() throws Exception {
        long id = createClaim();

        for (String next : new String[]{"UNDER_REVIEW", "APPROVED", "PAID"}) {
            mockMvc.perform(patch("/api/v1/claims/{id}/status", id)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(("{\"status\":\"" + next + "\"}").getBytes(StandardCharsets.UTF_8)))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(post("/api/v1/claims/{id}/assign", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"adjuster-001\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CLAIM_NOT_ASSIGNABLE"));
    }

    @Test
    void assignWithBlankAssignee_returns400() throws Exception {
        long id = createClaim();

        mockMvc.perform(post("/api/v1/claims/{id}/assign", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"   \"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void assignUnknownId_returns404() throws Exception {
        mockMvc.perform(post("/api/v1/claims/{id}/assign", 999_999L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assignee\":\"adjuster-001\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CLAIM_NOT_FOUND"));
    }
}