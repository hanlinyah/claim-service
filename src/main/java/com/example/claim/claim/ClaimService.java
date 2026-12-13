package com.example.claim.claim;

import com.example.claim.audit.ClaimAudit;
import com.example.claim.audit.ClaimAuditRepository;
import com.example.claim.claim.dto.ClaimResponse;
import com.example.claim.claim.dto.CreateClaimRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

import com.example.claim.common.PageResponse;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

@Service
public class ClaimService {

    private final ClaimRepository claimRepository;    
    private final ClaimAuditRepository claimAuditRepository;
    private final ClaimMapper claimMapper;
    private static final int MAX_PAGE_SIZE = 100;
    private static final String DEFAULT_SORT_PROPERTY = "createdAt";
    private final ApplicationEventPublisher eventPublisher;

    public ClaimService(ClaimRepository claimRepository,
	            ClaimMapper claimMapper,
	            ClaimAuditRepository claimAuditRepository,
	            ApplicationEventPublisher eventPublisher) {
		this.claimRepository = claimRepository;
		this.claimMapper = claimMapper;
		this.claimAuditRepository = claimAuditRepository;
		this.eventPublisher = eventPublisher;
	}

    @Transactional
    public ClaimResponse create(CreateClaimRequest request) {
        Claim claim = new Claim(
                generateClaimNo(),
                request.policyNo(),
                request.claimantName(),
                request.claimAmount()
        );
        Claim saved = claimRepository.saveAndFlush(claim);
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

    @Transactional(readOnly = true)
    public PageResponse<ClaimResponse> search(ClaimStatus status, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        Pageable pageable = PageRequest.of(
                safePage,
                safeSize,
                Sort.by(Sort.Direction.DESC, DEFAULT_SORT_PROPERTY)
                        .and(Sort.by(Sort.Direction.DESC, "id"))
        );

        Page<Claim> result = (status == null)
                ? claimRepository.findAll(pageable)
                : claimRepository.findByStatus(status, pageable);

        return PageResponse.from(result.map(claimMapper::toResponse));
    }
    
    @Transactional
    public ClaimResponse changeStatus(Long id, ClaimStatus target, String actor) {
        Claim claim = claimRepository.findById(id)
                .orElseThrow(() -> new ClaimNotFoundException(id));
        
        ClaimStatus from = claim.getStatus();

        claim.changeStatus(target);
        
        claimRepository.flush();   // 讓 version / updated_at 真正寫進 DB，並回填到 entity
        
        claimAuditRepository.save(
                ClaimAudit.statusChanged(id, from, target, normalizeActor(actor)));
        
        eventPublisher.publishEvent(new ClaimChangedEvent(id));

        return claimMapper.toResponse(claim);
    }
    
    @Transactional
    public ClaimResponse assign(Long id, String assignee, String actor) {
        Claim claim = claimRepository.findById(id)
                .orElseThrow(() -> new ClaimNotFoundException(id));

        claim.assignTo(assignee);

        claimRepository.flush();   // 讓 version 進版並回填，回應才是 DB 的結果
        
        claimAuditRepository.save(
                ClaimAudit.assigned(id, assignee, normalizeActor(actor)));
        
        eventPublisher.publishEvent(new ClaimChangedEvent(id));

        return claimMapper.toResponse(claim);
    }
    
    private static String normalizeActor(String actor) {
        return (actor == null || actor.isBlank()) ? "system" : actor;
    }
}