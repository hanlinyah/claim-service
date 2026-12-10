package com.example.claim.claim;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ClaimStatusTest {

    @Test
    void happyPath_isAllowed() {
        assertThat(ClaimStatus.SUBMITTED.canTransitionTo(ClaimStatus.UNDER_REVIEW)).isTrue();
        assertThat(ClaimStatus.UNDER_REVIEW.canTransitionTo(ClaimStatus.APPROVED)).isTrue();
        assertThat(ClaimStatus.UNDER_REVIEW.canTransitionTo(ClaimStatus.REJECTED)).isTrue();
        assertThat(ClaimStatus.APPROVED.canTransitionTo(ClaimStatus.PAID)).isTrue();
    }

    @Test
    void skippingSteps_isRejected() {
        assertThat(ClaimStatus.SUBMITTED.canTransitionTo(ClaimStatus.PAID)).isFalse();
        assertThat(ClaimStatus.SUBMITTED.canTransitionTo(ClaimStatus.APPROVED)).isFalse();
        assertThat(ClaimStatus.APPROVED.canTransitionTo(ClaimStatus.REJECTED)).isFalse();
    }

    @Test
    void terminalStatuses_haveNoOutgoingTransition() {
        assertThat(ClaimStatus.PAID.isTerminal()).isTrue();
        assertThat(ClaimStatus.REJECTED.isTerminal()).isTrue();
        assertThat(ClaimStatus.UNDER_REVIEW.isTerminal()).isFalse();
    }

    @Test
    void selfTransition_isNeverAllowed() {
        for (ClaimStatus status : ClaimStatus.values()) {
            assertThat(status.canTransitionTo(status)).isFalse();
        }
    }
}