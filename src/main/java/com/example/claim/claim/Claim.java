package com.example.claim.claim;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

@Entity
@Table(name = "claim")
public class Claim {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "claim_no", nullable = false, length = 32)
    private String claimNo;

    @Column(name = "policy_no", nullable = false, length = 32)
    private String policyNo;

    @Column(name = "claimant_name", nullable = false, length = 50)
    private String claimantName;

    @Column(name = "claim_amount", nullable = false, precision = 15, scale = 2)
    private BigDecimal claimAmount;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private ClaimStatus status;
    
    @Column(name = "assignee", length = 50)
    private String assignee;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
    
    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected Claim() {
        // JPA 需要 no-arg constructor
    }

    public Claim(String claimNo, String policyNo, String claimantName, BigDecimal claimAmount) {
        this.claimNo = claimNo;
        this.policyNo = policyNo;
        this.claimantName = claimantName;
        this.claimAmount = claimAmount.setScale(2, RoundingMode.HALF_UP);
        this.status = ClaimStatus.SUBMITTED;
    }
    
    public void changeStatus(ClaimStatus target) {
        if (!this.status.canTransitionTo(target)) {
            throw new InvalidClaimStatusTransitionException(this.status, target);
        }
        this.status = target;
    }
    /**
     * 派案：只允許「已送出且尚未指派」的案件。
     * 派案不等於開始審核，狀態仍由 changeStatus 管理。
     */
    public void assignTo(String assignee) {
        if (this.assignee != null) {
            throw new ClaimAlreadyAssignedException(this.id, this.assignee);
        }
        if (this.status != ClaimStatus.SUBMITTED) {
            throw new ClaimNotAssignableException(this.id, this.status);
        }
        this.assignee = assignee;
    }

    public Long getVersion() {
        return version;
    }

    @PrePersist
    void onCreate() {
        LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.MICROS);
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = LocalDateTime.now().truncatedTo(ChronoUnit.MICROS);
    }

    // getters...
    public Long getId() { return id; }
    public String getClaimNo() { return claimNo; }
    public String getPolicyNo() { return policyNo; }
    public String getClaimantName() { return claimantName; }
    public BigDecimal getClaimAmount() { return claimAmount; }
    public ClaimStatus getStatus() { return status; }
    public String getAssignee() { return assignee; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
}
