package com.example.claim.cache;

import com.example.claim.claim.ClaimChangedEvent;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class ClaimCacheEvictionListener {

    private final ClaimCacheService claimCacheService;

    public ClaimCacheEvictionListener(ClaimCacheService claimCacheService) {
        this.claimCacheService = claimCacheService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onClaimChanged(ClaimChangedEvent event) {
        claimCacheService.evict(event.claimId());
    }
}