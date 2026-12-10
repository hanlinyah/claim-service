package com.example.claim.claim.dto;

import com.example.claim.claim.ClaimStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record ClaimResponse(
        Long id,
        String claimNo,
        String policyNo,
        String claimantName,
        BigDecimal claimAmount,
        ClaimStatus status,
        String assignee,
        Long version,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
}