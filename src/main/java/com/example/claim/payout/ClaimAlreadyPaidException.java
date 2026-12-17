package com.example.claim.payout;

public class ClaimAlreadyPaidException extends RuntimeException {

    public ClaimAlreadyPaidException(Long claimId) {
        super("claim " + claimId + " 已完成給付");
    }
}