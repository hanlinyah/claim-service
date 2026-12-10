package com.example.claim.claim;

import com.example.claim.support.MySqlTestcontainers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ImportTestcontainers(MySqlTestcontainers.class)
class ClaimOptimisticLockTest {

    @Autowired
    private ClaimRepository claimRepository;

    @Test
    void staleCopy_cannotOverwriteNewerVersion() {
        Claim original = claimRepository.save(
                new Claim("CLM-LOCK-0001", "P-LOCK", "鎖測試", new BigDecimal("100.00")));
        Long id = original.getId();

        // 兩個獨立的讀取 → 兩份 detached 快照，version 都是 0
        Claim first = claimRepository.findById(id).orElseThrow();
        Claim second = claimRepository.findById(id).orElseThrow();
        assertThat(first.getVersion()).isEqualTo(second.getVersion());

        // 第一個人先更新成功 → version 0 變 1
        first.changeStatus(ClaimStatus.UNDER_REVIEW);
        Claim firstSaved = claimRepository.saveAndFlush(first);
        assertThat(firstSaved.getVersion()).isEqualTo(1L);

        // 第二個人拿舊快照更新 → UPDATE ... WHERE version = 0 → 影響 0 列 → 例外
        second.changeStatus(ClaimStatus.UNDER_REVIEW);
        assertThatThrownBy(() -> claimRepository.saveAndFlush(second))
                .isInstanceOf(ObjectOptimisticLockingFailureException.class);
    }
}