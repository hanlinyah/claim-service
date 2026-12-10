package com.example.claim.claim.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AssignClaimRequest(
        @NotBlank(message = "assignee 不可為空")
        @Size(max = 50, message = "assignee 長度不可超過 50")
        String assignee
) {
}