package com.example.claim.claim;

public class ClaimNotAssignableException extends RuntimeException {

    public ClaimNotAssignableException(Long id, ClaimStatus status) {
        super("理賠案件 " + id + " 目前狀態為 " + status + "，不可派案");
    }
}