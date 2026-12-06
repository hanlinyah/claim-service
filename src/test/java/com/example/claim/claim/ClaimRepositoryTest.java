package com.example.claim.claim;

import com.example.claim.support.MySqlTestcontainers;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ImportTestcontainers(MySqlTestcontainers.class)
@Transactional
class ClaimRepositoryTest {

    @Autowired
    private ClaimRepository claimRepository;
    
    @Autowired
    private EntityManager entityManager;

    @Test
    void duplicateClaimNo_violatesUniqueKey() {
        claimRepository.saveAndFlush(
                new Claim("CLM-DUP-0001", "P2026001", "王小明", new BigDecimal("100.00")));

        assertThatThrownBy(() -> claimRepository.saveAndFlush(
                new Claim("CLM-DUP-0001", "P2026002", "陳大文", new BigDecimal("200.00"))))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void claimAmount_isNormalizedToTwoDecimalsOnCreation() {
        Claim saved = claimRepository.saveAndFlush(
                new Claim("CLM-SCALE-0001", "P2026003", "林小華", new BigDecimal("12345.678")));

        assertThat(saved.getClaimAmount()).isEqualByComparingTo("12345.68");
    }

    @Test
    void claimAmount_isStoredWithTwoDecimalsInDatabase() {
        Claim saved = claimRepository.saveAndFlush(
                new Claim("CLM-SCALE-0002", "P2026004", "林小華", new BigDecimal("12345.678")));

        entityManager.clear();   // 證明「DB 存的」也是 2 位，不是只有記憶體

        Claim reloaded = claimRepository.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getClaimAmount()).isEqualByComparingTo("12345.68");
    }
}