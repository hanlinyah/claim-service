package com.example.claim.claim;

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ImportTestcontainers(MySqlTestcontainers.class)
@Transactional
class ClaimApiIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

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
                .andExpect(jsonPath("$.data.claimAmount").value(12500.50));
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
}