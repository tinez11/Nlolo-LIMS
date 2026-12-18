package tz.co.nlolo.lifeplatform.policy.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import tz.co.nlolo.lifeplatform.policy.api.PolicyEducationTermsView;

/** An education-formula policy's terms (policy V46). Written once, by issuance; never changed. */
@Entity
@Table(name = "education_terms", schema = "policy")
public class PolicyEducationTerms {
    @Id @Column(name = "policy_number") private String policyNumber;
    @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "mode", nullable = false) private String mode;
    @Column(name = "amount", nullable = false) private BigDecimal amount;
    @Column(name = "ptd", nullable = false) private boolean ptd;
    @Column(name = "ci", nullable = false) private boolean ci;
    @Column(name = "inflation_percent", nullable = false) private BigDecimal inflationPercent;
    @Column(name = "payout", nullable = false) private String payout;
    @Column(name = "instalment_years") private Integer instalmentYears;
    @Column(name = "instalment_frequency") private String instalmentFrequency;
    @Column(name = "channel", nullable = false) private String channel;
    @Column(name = "original_sum_assured", nullable = false) private BigDecimal originalSumAssured;
    @Column(name = "maturity_fund", nullable = false) private BigDecimal maturityFund;
    @Column(name = "immediate_benefit", nullable = false) private BigDecimal immediateBenefit;
    @Column(name = "instalment_amount") private BigDecimal instalmentAmount;
    @Column(name = "instalment_count", nullable = false) private int instalmentCount;
    @Column(name = "formula_premium", nullable = false) private BigDecimal formulaPremium;
    @Column(name = "recorded_by", nullable = false) private String recordedBy;
    @Column(name = "recorded_at", nullable = false) private Instant recordedAt = Instant.now();
    /** The one claim this plan paid (Step 3, policy V47): null until then. */
    @Column(name = "event_date") private java.time.LocalDate eventDate;
    @Column(name = "event_claim_id") private UUID eventClaimId;
    /** The instalment years after maturity (Step 4, policy V48): what is still to pay, when it ended, a parent's death. */
    @Column(name = "payouts_remaining") private Integer payoutsRemaining;
    @Column(name = "payouts_ended_on") private java.time.LocalDate payoutsEndedOn;
    @Column(name = "parent_died_on") private java.time.LocalDate parentDiedOn;
    // The agent's commission per payment, as priced (policy V49): null on a plan issued before it.
    @Column(name = "commission_first_year") private BigDecimal commissionFirstYear;
    @Column(name = "commission_renewal") private BigDecimal commissionRenewal;

    protected PolicyEducationTerms() {}

    public PolicyEducationTerms(UUID tenantId, PolicyEducationTermsView terms, String recordedBy) {
        this.policyNumber = terms.policyNumber();
        this.tenantId = tenantId;
        this.mode = terms.mode();
        this.amount = terms.amount();
        this.ptd = terms.ptd();
        this.ci = terms.ci();
        this.inflationPercent = terms.inflationPercent();
        this.payout = terms.payout();
        this.instalmentYears = terms.instalmentYears();
        this.instalmentFrequency = terms.instalmentFrequency();
        this.channel = terms.channel();
        this.originalSumAssured = terms.originalSumAssured();
        this.maturityFund = terms.maturityFund();
        this.immediateBenefit = terms.immediateBenefit();
        this.instalmentAmount = terms.instalmentAmount();
        this.instalmentCount = terms.instalmentCount();
        this.formulaPremium = terms.formulaPremium();
        this.commissionFirstYear = terms.commissionFirstYear();
        this.commissionRenewal = terms.commissionRenewal();
        this.recordedBy = recordedBy;
    }

    public PolicyEducationTermsView toView() {
        return new PolicyEducationTermsView(policyNumber, mode, amount, ptd, ci, inflationPercent, payout,
            instalmentYears, instalmentFrequency, channel, originalSumAssured, maturityFund, immediateBenefit,
            instalmentAmount, instalmentCount, formulaPremium, eventDate, eventClaimId, payoutsRemaining, payoutsEndedOn,
            parentDiedOn, commissionFirstYear, commissionRenewal);
    }

    /** Whether this plan pays its education money in instalments. */
    public boolean paysInstalments() { return "INSTALMENTS".equals(payout); }

    /**
     * What is still to pay (Step 4). False when it is what was already recorded -- a redelivered payment. At zero the
     * instalments have ended, on {@code asOf}.
     */
    public boolean recordPayoutsRemaining(int remaining, java.time.LocalDate asOf) {
        if (payoutsRemaining != null && payoutsRemaining == remaining) return false;
        this.payoutsRemaining = remaining;
        if (remaining == 0 && payoutsEndedOn == null) this.payoutsEndedOn = asOf;
        return true;
    }

    /** The parent died during the instalment years (Step 4). False when already recorded. */
    public boolean recordParentDeath(java.time.LocalDate dateOfDeath) {
        if (parentDiedOn != null) return false;
        this.parentDiedOn = dateOfDeath;
        return true;
    }

    public Integer getPayoutsRemaining() { return payoutsRemaining; }
    public java.time.LocalDate getPayoutsEndedOn() { return payoutsEndedOn; }
    public java.time.LocalDate getParentDiedOn() { return parentDiedOn; }
    public BigDecimal getInstalmentAmount() { return instalmentAmount; }
    public int getInstalmentCount() { return instalmentCount; }
    public String getInstalmentFrequency() { return instalmentFrequency; }

    /**
     * The one event this plan pays (Step 3). Idempotent for the same claim: false when it was already recorded.
     * A different claim is the caller's to refuse.
     */
    public boolean recordEvent(UUID claimId, java.time.LocalDate date) {
        if (claimId.equals(eventClaimId)) return false;
        this.eventClaimId = claimId;
        this.eventDate = date;
        return true;
    }

    public UUID getEventClaimId() { return eventClaimId; }
    public java.time.LocalDate getEventDate() { return eventDate; }
}
