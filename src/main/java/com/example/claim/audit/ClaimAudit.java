package com.example.claim.audit;

import com.example.claim.claim.ClaimStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

@Entity
@Table(name = "claim_audit")
public class ClaimAudit {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "claim_id", nullable = false)
    private Long claimId;

    @Enumerated(EnumType.STRING)
    @Column(name = "action", nullable = false, length = 20)
    private ClaimAuditAction action;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", length = 20)
    private ClaimStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", length = 20)
    private ClaimStatus toStatus;

    @Column(name = "assignee", length = 50)
    private String assignee;

    @Column(name = "actor", nullable = false, length = 50)
    private String actor;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    protected ClaimAudit() {
        // JPA
    }

    private ClaimAudit(Long claimId, ClaimAuditAction action, ClaimStatus fromStatus,
                       ClaimStatus toStatus, String assignee, String actor) {
        this.claimId = claimId;
        this.action = action;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.assignee = assignee;
        this.actor = actor;
    }

    public static ClaimAudit statusChanged(Long claimId, ClaimStatus from, ClaimStatus to, String actor) {
        return new ClaimAudit(claimId, ClaimAuditAction.STATUS_CHANGED, from, to, null, actor);
    }

    public static ClaimAudit assigned(Long claimId, String assignee, String actor) {
        return new ClaimAudit(claimId, ClaimAuditAction.ASSIGNED, null, null, assignee, actor);
    }

    @PrePersist
    void onCreate() {
        this.createdAt = LocalDateTime.now().truncatedTo(ChronoUnit.MICROS);
    }

    public Long getId() { return id; }
    public Long getClaimId() { return claimId; }
    public ClaimAuditAction getAction() { return action; }
    public ClaimStatus getFromStatus() { return fromStatus; }
    public ClaimStatus getToStatus() { return toStatus; }
    public String getAssignee() { return assignee; }
    public String getActor() { return actor; }
    public LocalDateTime getCreatedAt() { return createdAt; }
}