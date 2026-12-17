package com.example.claim.payout;

import com.example.claim.claim.ClaimStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record PayoutResponse(
        Long payoutId,
        Long claimId,
        String idempotencyKey,
        BigDecimal amount,
        PayoutStatus payoutStatus,
        LocalDateTime paidAt,
        ClaimStatus claimStatus,
        Long claimVersion
) {
}