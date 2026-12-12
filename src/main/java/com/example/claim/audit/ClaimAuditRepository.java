package com.example.claim.audit;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ClaimAuditRepository extends JpaRepository<ClaimAudit, Long> {

    List<ClaimAudit> findByClaimIdOrderByIdAsc(Long claimId);

    long countByClaimId(Long claimId);
}