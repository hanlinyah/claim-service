package com.example.claim.claim;

import com.example.claim.claim.dto.ClaimResponse;
import com.example.claim.claim.dto.CreateClaimRequest;
import com.example.claim.cache.ClaimCacheService;
import com.example.claim.claim.dto.AssignClaimRequest;
import com.example.claim.claim.dto.ChangeClaimStatusRequest;
import com.example.claim.common.ApiResponse;
import com.example.claim.common.PageResponse;
import com.example.claim.payout.PayoutResponse;
import com.example.claim.payout.PayoutService;

import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;

@RestController
@RequestMapping("/api/v1/claims")
public class ClaimController {

    private final ClaimService claimService;
    private final ClaimCacheService claimCacheService;
    private final PayoutService payoutService;

    public ClaimController(ClaimService claimService,
                           ClaimCacheService claimCacheService,
                           PayoutService payoutService) {
        this.claimService = claimService;
        this.claimCacheService = claimCacheService;
        this.payoutService = payoutService;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<ClaimResponse>> create(@Valid @RequestBody CreateClaimRequest request) {
        ClaimResponse created = claimService.create(request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}")
                .buildAndExpand(created.id())
                .toUri();
        return ResponseEntity.created(location).body(ApiResponse.ok(created));
    }

    @GetMapping("/{id}")
    public ApiResponse<ClaimResponse> getById(@PathVariable Long id) {
        return ApiResponse.ok(claimCacheService.getById(id));
    }
    
    @GetMapping
    public ApiResponse<PageResponse<ClaimResponse>> search(
            @RequestParam(required = false) ClaimStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(claimService.search(status, page, size));
    }
    
    @PatchMapping("/{id}/status")
    public ApiResponse<ClaimResponse> changeStatus(
            @PathVariable Long id,
            @RequestHeader(value = "X-Actor", defaultValue = "system") String actor,
            @Valid @RequestBody ChangeClaimStatusRequest request
    ) {
        return ApiResponse.ok(claimService.changeStatus(id, request.status(),actor));
    }
    
    @PostMapping("/{id}/assign")
    public ApiResponse<ClaimResponse> assign(
            @PathVariable Long id,
            @RequestHeader(value = "X-Actor", defaultValue = "system") String actor,
            @Valid @RequestBody AssignClaimRequest request
    ) {
        return ApiResponse.ok(claimService.assign(id, request.assignee(),actor));
    }
    
    @PostMapping("/{id}/payout")
    public ApiResponse<PayoutResponse> payout(
            @PathVariable Long id,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "X-Actor", defaultValue = "system") String actor
    ) {
        return ApiResponse.ok(payoutService.payout(id, idempotencyKey, actor));
    }
}