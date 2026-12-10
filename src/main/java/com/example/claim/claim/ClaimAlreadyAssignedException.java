package com.example.claim.claim;

public class ClaimAlreadyAssignedException extends RuntimeException {

    public ClaimAlreadyAssignedException(Long id, String assignee) {
        super("理賠案件 " + id + " 已指派給 " + assignee);
    }
}