package com.example.claim.claim;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ClaimAssignmentTest {

    private Claim newClaim() {
        return new Claim("CLM-ASSIGN-0001", "P-ASSIGN", "王小明", new BigDecimal("100.00"));
    }

    @Test
    void assignTo_setsAssignee_withoutChangingStatus() {
        Claim claim = newClaim();

        claim.assignTo("adjuster-a");

        assertThat(claim.getAssignee()).isEqualTo("adjuster-a");
        assertThat(claim.getStatus()).isEqualTo(ClaimStatus.SUBMITTED);
    }

    @Test
    void assignTo_twice_isRejected() {
        Claim claim = newClaim();
        claim.assignTo("adjuster-a");

        assertThatThrownBy(() -> claim.assignTo("adjuster-b"))
                .isInstanceOf(ClaimAlreadyAssignedException.class)
                .hasMessageContaining("adjuster-a");
    }

    @Test
    void assignTo_nonSubmittedClaim_isRejected() {
        Claim claim = newClaim();
        claim.changeStatus(ClaimStatus.UNDER_REVIEW);

        assertThatThrownBy(() -> claim.assignTo("adjuster-a"))
                .isInstanceOf(ClaimNotAssignableException.class)
                .hasMessageContaining("UNDER_REVIEW");
    }
}