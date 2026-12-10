package com.example.claim.claim;

import com.example.claim.claim.dto.ClaimResponse;
import org.springframework.stereotype.Component;

@Component
public class ClaimMapper {

    public ClaimResponse toResponse(Claim claim) {
        return new ClaimResponse(
                claim.getId(),
                claim.getClaimNo(),
                claim.getPolicyNo(),
                claim.getClaimantName(),
                claim.getClaimAmount(),
                claim.getStatus(),
                claim.getAssignee(),
                claim.getVersion(),
                claim.getCreatedAt(),
                claim.getUpdatedAt()
        );
    }
}