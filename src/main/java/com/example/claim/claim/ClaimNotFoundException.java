package com.example.claim.claim;

public class ClaimNotFoundException extends RuntimeException {

    public ClaimNotFoundException(Long id) {
        super("找不到理賠案件 id=" + id);
    }
}
