package com.example.claim.claim.dto;

import com.example.claim.claim.ClaimStatus;
import jakarta.validation.constraints.NotNull;

public record ChangeClaimStatusRequest(
        @NotNull(message = "status 不可為空")
        ClaimStatus status
) {
}