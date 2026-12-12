package com.example.claim.claim;

import com.example.claim.audit.ClaimAuditRepository;
import com.example.claim.support.MySqlTestcontainers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ImportTestcontainers(MySqlTestcontainers.class)
class ClaimAuditRollbackTest {

    @Autowired
    private ClaimService claimService;

    @Autowired
    private ClaimRepository claimRepository;

    @Autowired
    private ClaimAuditRepository claimAuditRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private Claim newClaim() {
        return claimRepository.saveAndFlush(new Claim(
                "CLM-RB-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                "P-RB", "rollback", new BigDecimal("100.00")));
    }

    @Test
    void laterFailure_rollsBackClaimAndAudit() {
        Long id = newClaim().getId();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            claimService.changeStatus(id, ClaimStatus.UNDER_REVIEW, "tester");
            throw new IllegalStateException("模擬後續步驟失敗");
        })).isInstanceOf(IllegalStateException.class);

        Claim reloaded = claimRepository.findById(id).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(ClaimStatus.SUBMITTED);
        assertThat(reloaded.getVersion()).isZero();
        assertThat(claimAuditRepository.countByClaimId(id)).isZero();
    }

    @Test
    void commit_persistsClaimAndAuditTogether() {
        Long id = newClaim().getId();

        claimService.changeStatus(id, ClaimStatus.UNDER_REVIEW, "tester");

        Claim reloaded = claimRepository.findById(id).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(ClaimStatus.UNDER_REVIEW);
        assertThat(reloaded.getVersion()).isEqualTo(1L);
        assertThat(claimAuditRepository.countByClaimId(id)).isEqualTo(1L);
    }
}