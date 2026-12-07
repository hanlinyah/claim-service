package com.example.claim.claim;

import com.example.claim.claim.dto.ClaimResponse;
import com.example.claim.claim.dto.CreateClaimRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

@Service
public class ClaimService {

    private final ClaimRepository claimRepository;
    private final ClaimMapper claimMapper;

    public ClaimService(ClaimRepository claimRepository, ClaimMapper claimMapper) {
        this.claimRepository = claimRepository;
        this.claimMapper = claimMapper;
    }

    @Transactional
    public ClaimResponse create(CreateClaimRequest request) {
        Claim claim = new Claim(
                generateClaimNo(),
                request.policyNo(),
                request.claimantName(),
                request.claimAmount()
        );
        Claim saved = claimRepository.save(claim);
        return claimMapper.toResponse(saved);
    }

    @Transactional(readOnly = true)
    public ClaimResponse getById(Long id) {
        return claimRepository.findById(id)
                .map(claimMapper::toResponse)
                .orElseThrow(() -> new ClaimNotFoundException(id));
    }

    private String generateClaimNo() {
        String date = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        return "CLM" + date + suffix;
    }
}