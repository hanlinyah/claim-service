package com.example.claim.claim;

public class InvalidClaimStatusTransitionException extends RuntimeException {

    private final ClaimStatus from;
    private final ClaimStatus to;

    public InvalidClaimStatusTransitionException(ClaimStatus from, ClaimStatus to) {
        super("理賠狀態不可由 " + from + " 轉為 " + to);
        this.from = from;
        this.to = to;
    }

    public ClaimStatus getFrom() {
        return from;
    }

    public ClaimStatus getTo() {
        return to;
    }
}