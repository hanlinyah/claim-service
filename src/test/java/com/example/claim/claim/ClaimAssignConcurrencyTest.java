package com.example.claim.claim;

import com.example.claim.support.MySqlTestcontainers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ImportTestcontainers(MySqlTestcontainers.class)
class ClaimAssignConcurrencyTest {

    private static final int THREADS = 10;

    @Autowired
    private ClaimRepository claimRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void optimisticLock_allowsOnlyOneOfTenConcurrentAssigns() throws Exception {
        Claim seed = claimRepository.saveAndFlush(new Claim(
                "CLM-RACE-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                "P-RACE", "併發測試", new BigDecimal("500.00")));
        Long id = seed.getId();

        CyclicBarrier allHaveRead = new CyclicBarrier(THREADS);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        List<Throwable> unexpected = new CopyOnWriteArrayList<>();

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);

        for (int i = 0; i < THREADS; i++) {
            String assignee = "adjuster-" + i;
            pool.submit(() -> {
                TransactionTemplate tx = new TransactionTemplate(transactionManager);
                try {
                    tx.executeWithoutResult(status -> {
                        Claim claim = claimRepository.findById(id).orElseThrow();

                        // 關鍵：10 個交易都讀到 version=0 之後，才放行寫入
                        awaitAllReaders(allHaveRead);

                        claim.assignTo(assignee);
                        claimRepository.flush();
                    });
                    successes.incrementAndGet();
                } catch (ObjectOptimisticLockingFailureException ex) {
                    conflicts.incrementAndGet();
                } catch (Throwable ex) {
                    unexpected.add(ex);
                }
            });
        }

        pool.shutdown();
        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();

        assertThat(unexpected).isEmpty();
        assertThat(successes.get()).isEqualTo(1);
        assertThat(conflicts.get()).isEqualTo(THREADS - 1);

        Claim reloaded = claimRepository.findById(id).orElseThrow();
        assertThat(reloaded.getAssignee()).startsWith("adjuster-");
        assertThat(reloaded.getVersion()).isEqualTo(1L);
    }

    private static void awaitAllReaders(CyclicBarrier barrier) {
        try {
            barrier.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted at barrier", ex);
        } catch (BrokenBarrierException | TimeoutException ex) {
            throw new IllegalStateException("barrier broken or timed out", ex);
        }
    }
}