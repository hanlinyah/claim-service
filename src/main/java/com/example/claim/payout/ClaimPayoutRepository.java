package com.example.claim.payout;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ClaimPayoutRepository extends JpaRepository<ClaimPayout, Long> {

    Optional<ClaimPayout> findByClaimId(Long claimId);

    long countByClaimId(Long claimId);
}