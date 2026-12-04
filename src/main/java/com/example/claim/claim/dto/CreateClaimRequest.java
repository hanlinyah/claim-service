package com.example.claim.claim.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record CreateClaimRequest(

        @NotBlank(message = "policyNo 不可為空")
        @Size(max = 32, message = "policyNo 長度不可超過 32")
        String policyNo,

        @NotBlank(message = "claimantName 不可為空")
        @Size(max = 50, message = "claimantName 長度不可超過 50")
        String claimantName,

        @NotNull(message = "claimAmount 不可為空")
        @DecimalMin(value = "0.01", message = "claimAmount 必須大於 0")
        @Digits(integer = 13, fraction = 2, message = "claimAmount 格式錯誤")
        BigDecimal claimAmount
) {
}