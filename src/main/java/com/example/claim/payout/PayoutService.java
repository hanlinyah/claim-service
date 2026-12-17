package com.example.claim.payout;

import com.example.claim.claim.Claim;
import com.example.claim.claim.ClaimMapper;
import com.example.claim.claim.ClaimNotFoundException;
import com.example.claim.claim.ClaimRepository;
import com.example.claim.claim.ClaimService;
import com.example.claim.claim.ClaimStatus;
import com.example.claim.claim.InvalidClaimStatusTransitionException;
import com.example.claim.claim.dto.ClaimResponse;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.regex.Pattern;

@Service
public class PayoutService {

    private static final Pattern IDEMPOTENCY_KEY_PATTERN =
            Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    private final ClaimRepository claimRepository;
    private final ClaimPayoutRepository payoutRepository;
    private final ClaimService claimService;
    private final ClaimMapper claimMapper;
    private final TransactionTemplate transactionTemplate;

    public PayoutService(ClaimRepository claimRepository,
                         ClaimPayoutRepository payoutRepository,
                         ClaimService claimService,
                         ClaimMapper claimMapper,
                         PlatformTransactionManager transactionManager) {
        this.claimRepository = claimRepository;
        this.payoutRepository = payoutRepository;
        this.claimService = claimService;
        this.claimMapper = claimMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 刻意不加 @Transactional：duplicate key 例外必須在交易外接住，
     * 才能用新的交易重查「贏家」的 payout 並重放回應。
     */
    public PayoutResponse payout(Long claimId, String idempotencyKey, String actor) {
        String key = validateKey(idempotencyKey);

        // 快速路徑：已給付過（同 key 重放、不同 key 拒絕）
        Optional<ClaimPayout> existing = payoutRepository.findByClaimId(claimId);
        if (existing.isPresent()) {
            return replayOrReject(existing.get(), key);
        }

        try {
            return transactionTemplate.execute(status -> doPayout(claimId, key, actor));
        } catch (DataIntegrityViolationException
                 | ObjectOptimisticLockingFailureException
                 | InvalidClaimStatusTransitionException ex) {
            // 併發落敗：重查贏家
            return payoutRepository.findByClaimId(claimId)
                    .map(payout -> replayOrReject(payout, key))
                    .orElseThrow(() -> ex);
        }
    }

    private PayoutResponse doPayout(Long claimId, String key, String actor) {
        Claim claim = claimRepository.findById(claimId)
                .orElseThrow(() -> new ClaimNotFoundException(claimId));

        if (claim.getStatus() != ClaimStatus.APPROVED) {
            throw new InvalidClaimStatusTransitionException(claim.getStatus(), ClaimStatus.PAID);
        }

        // 先 insert payout：讓 unique constraint 決定誰是贏家
        ClaimPayout payout = payoutRepository.saveAndFlush(
                new ClaimPayout(claimId, key, claim.getClaimAmount()));

        // 交易內改狀態、寫稽核、發事件；任何一步失敗都會連 payout 一起 rollback
        ClaimResponse claimResponse = claimService.changeStatus(claimId, ClaimStatus.PAID, actor);

        return new PayoutResponse(
                payout.getId(),
                claimId,
                key,
                payout.getAmount(),
                payout.getStatus(),
                payout.getPaidAt(),
                claimResponse.status(),
                claimResponse.version()
        );
    }

    private PayoutResponse replayOrReject(ClaimPayout payout, String key) {
        if (!payout.getIdempotencyKey().equals(key)) {
            throw new ClaimAlreadyPaidException(payout.getClaimId());
        }

        Claim claim = claimRepository.findById(payout.getClaimId())
                .orElseThrow(() -> new ClaimNotFoundException(payout.getClaimId()));
        ClaimResponse claimResponse = claimMapper.toResponse(claim);

        return new PayoutResponse(
                payout.getId(),
                payout.getClaimId(),
                payout.getIdempotencyKey(),
                payout.getAmount(),
                payout.getStatus(),
                payout.getPaidAt(),
                claimResponse.status(),
                claimResponse.version()
        );
    }

    private String validateKey(String key) {
        if (key == null || !IDEMPOTENCY_KEY_PATTERN.matcher(key).matches()) {
            throw new InvalidIdempotencyKeyException(
                    "Idempotency-Key 必須是 1–64 字元的英數、-、_");
        }
        return key;
    }
}