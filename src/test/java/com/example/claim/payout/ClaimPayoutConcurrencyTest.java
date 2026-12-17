package com.example.claim.payout;

import com.example.claim.audit.ClaimAuditRepository;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ImportTestcontainers({MySqlTestcontainers.class, RedisTestcontainers.class})
class ClaimPayoutConcurrencyTest {

    private static final int THREADS = 10;

    @Autowired
    private PayoutService payoutService;

    @Autowired
    private ClaimService claimService;

    @Autowired
    private ClaimRepository claimRepository;

    @Autowired
    private ClaimPayoutRepository payoutRepository;

    @Autowired
    private ClaimAuditRepository auditRepository;

    @Test
    void sameKey_concurrentRequests_allGetSamePayout_andOnlyOneRow() throws Exception {
        Long id = createApprovedClaim();

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        List<Future<PayoutResponse>> futures = new ArrayList<>();

        for (int i = 0; i < THREADS; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return payoutService.payout(id, "same-key", "tester");
            }));
        }

        start.countDown();

        Set<Long> payoutIds = new HashSet<>();
        Set<LocalDateTime> paidAts = new HashSet<>();
        for (Future<PayoutResponse> future : futures) {
            PayoutResponse response = future.get(30, TimeUnit.SECONDS);
            payoutIds.add(response.payoutId());
            paidAts.add(response.paidAt());
        }

        pool.shutdown();
        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();

        assertThat(payoutIds).hasSize(1);
        assertThat(paidAts).hasSize(1);
        assertThat(payoutRepository.countByClaimId(id)).isEqualTo(1);
        assertThat(auditRepository.countByClaimId(id)).isEqualTo(3);

        Claim reloaded = claimRepository.findById(id).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(ClaimStatus.PAID);
        assertThat(reloaded.getVersion()).isEqualTo(3L);
    }

    @Test
    void differentKeys_concurrentRequests_onlyOneSucceeds() throws Exception {
        Long id = createApprovedClaim();

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        AtomicInteger successes = new AtomicInteger();
        List<Throwable> failures = new CopyOnWriteArrayList<>();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < THREADS; i++) {
            String key = "key-" + i;
            futures.add(pool.submit(() -> {
                try {
                    start.await();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    failures.add(ex);
                    return;
                }
                try {
                    payoutService.payout(id, key, "tester");
                    successes.incrementAndGet();
                } catch (Throwable ex) {
                    failures.add(ex);
                }
            }));
        }

        start.countDown();

        for (Future<?> future : futures) {
            future.get(30, TimeUnit.SECONDS);
        }

        pool.shutdown();
        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();

        assertThat(successes.get()).isEqualTo(1);
        assertThat(failures).hasSize(THREADS - 1);
        assertThat(failures).allSatisfy(ex ->
                assertThat(ex).isInstanceOf(ClaimAlreadyPaidException.class));

        assertThat(payoutRepository.countByClaimId(id)).isEqualTo(1);
        assertThat(auditRepository.countByClaimId(id)).isEqualTo(3);

        Claim reloaded = claimRepository.findById(id).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(ClaimStatus.PAID);
        assertThat(reloaded.getVersion()).isEqualTo(3L);
    }

    private Long createApprovedClaim() {
        Claim seed = claimRepository.saveAndFlush(new Claim(
                "CLM-PAY-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                "P-PAY-RACE",
                "併發給付測試",
                new BigDecimal("12500.50")
        ));

        claimService.changeStatus(seed.getId(), ClaimStatus.UNDER_REVIEW, "tester");
        claimService.changeStatus(seed.getId(), ClaimStatus.APPROVED, "tester");
        return seed.getId();
    }
}