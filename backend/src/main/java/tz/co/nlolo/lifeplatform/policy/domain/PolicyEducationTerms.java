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
        this.recordedBy = recordedBy;
    }

    public PolicyEducationTermsView toView() {
        return new PolicyEducationTermsView(policyNumber, mode, amount, ptd, ci, inflationPercent, payout,
            instalmentYears, instalmentFrequency, channel, originalSumAssured, maturityFund, immediateBenefit,
            instalmentAmount, instalmentCount, formulaPremium);
    }
}
