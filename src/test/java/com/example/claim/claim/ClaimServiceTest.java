package com.example.claim.claim;

import com.example.claim.audit.ClaimAudit;
import com.example.claim.audit.ClaimAuditRepository;
import com.example.claim.claim.dto.ClaimResponse;
import com.example.claim.claim.dto.CreateClaimRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ClaimServiceTest {

    private ClaimRepository claimRepository;
    private ClaimAuditRepository claimAuditRepository;
    private ClaimService claimService;
    private ApplicationEventPublisher eventPublisher;

    @BeforeEach
    void setUp() {
        claimRepository = mock(ClaimRepository.class);
        claimAuditRepository = mock(ClaimAuditRepository.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        claimService = new ClaimService(
                claimRepository, new ClaimMapper(), claimAuditRepository, eventPublisher);
    }

    @Test
    void create_generatesClaimNo_andSetsSubmittedStatus() {
        CreateClaimRequest request =
                new CreateClaimRequest("P2026001", "王小明", new BigDecimal("12500.5"));

        when(claimRepository.saveAndFlush(any(Claim.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        ClaimResponse response = claimService.create(request);

        ArgumentCaptor<Claim> captor = ArgumentCaptor.forClass(Claim.class);
        verify(claimRepository).saveAndFlush(captor.capture());
        Claim saved = captor.getValue();

        assertThat(saved.getClaimNo()).startsWith("CLM");
        assertThat(saved.getClaimNo()).hasSize(19);
        assertThat(saved.getStatus()).isEqualTo(ClaimStatus.SUBMITTED);
        assertThat(saved.getClaimAmount()).isEqualByComparingTo("12500.50");
        assertThat(saved.getClaimAmount().scale()).isEqualTo(2);

        assertThat(response.claimNo()).isEqualTo(saved.getClaimNo());
        assertThat(response.status()).isEqualTo(ClaimStatus.SUBMITTED);
    }

    @Test
    void create_doesNotTrustClientSuppliedFields() {
        CreateClaimRequest request =
                new CreateClaimRequest("P2026002", "陳大文", new BigDecimal("1.00"));

        when(claimRepository.saveAndFlush(any(Claim.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        claimService.create(request);

        ArgumentCaptor<Claim> captor = ArgumentCaptor.forClass(Claim.class);
        verify(claimRepository).saveAndFlush(captor.capture());

        // 初始狀態一定由系統決定，不是 client 決定
        assertThat(captor.getValue().getStatus()).isEqualTo(ClaimStatus.SUBMITTED);
    }

    @Test
    void getById_throwsClaimNotFound_whenMissing() {
        when(claimRepository.findById(999_999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> claimService.getById(999_999L))
                .isInstanceOf(ClaimNotFoundException.class)
                .hasMessageContaining("999999");
    }
    @Test
    void changeStatus_throwsWhenTransitionIsIllegal() {
        Claim paid = new Claim("CLM-PAID-0001", "P1", "王小明", new BigDecimal("100.00"));
        paid.changeStatus(ClaimStatus.UNDER_REVIEW);
        paid.changeStatus(ClaimStatus.APPROVED);
        paid.changeStatus(ClaimStatus.PAID);

        when(claimRepository.findById(1L)).thenReturn(Optional.of(paid));

        assertThatThrownBy(() -> claimService.changeStatus(1L, ClaimStatus.SUBMITTED, "tester"))
                .isInstanceOf(InvalidClaimStatusTransitionException.class)
                .hasMessageContaining("PAID");
    }
    @Test
    void changeStatus_savesAuditWithFromAndTo() {
        Claim claim = new Claim("CLM-AUDIT-0001", "P1", "王小明", new BigDecimal("100.00"));
        when(claimRepository.findById(1L)).thenReturn(Optional.of(claim));

        claimService.changeStatus(1L, ClaimStatus.UNDER_REVIEW, "adjuster-007");

        ArgumentCaptor<ClaimAudit> captor = ArgumentCaptor.forClass(ClaimAudit.class);
        verify(claimAuditRepository).save(captor.capture());
        assertThat(captor.getValue().getFromStatus()).isEqualTo(ClaimStatus.SUBMITTED);
        assertThat(captor.getValue().getToStatus()).isEqualTo(ClaimStatus.UNDER_REVIEW);
        assertThat(captor.getValue().getActor()).isEqualTo("adjuster-007");
    }
    @Test
    void changeStatus_publishesClaimChangedEvent() {
        Claim claim = new Claim("CLM-EVT-0001", "P1", "王小明", new BigDecimal("100.00"));
        when(claimRepository.findById(1L)).thenReturn(Optional.of(claim));

        claimService.changeStatus(1L, ClaimStatus.UNDER_REVIEW, "tester");

        verify(eventPublisher).publishEvent(new ClaimChangedEvent(1L));
    }
}