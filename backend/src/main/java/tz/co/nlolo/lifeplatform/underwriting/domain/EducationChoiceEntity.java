package tz.co.nlolo.lifeplatform.underwriting.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import tz.co.nlolo.lifeplatform.product.api.EducationQuoteInput;
import tz.co.nlolo.lifeplatform.product.api.PayoutFrequency;
import tz.co.nlolo.lifeplatform.underwriting.api.EducationChoice;

/** An education-formula case's options (underwriting V25). Changeable until decided. */
@Entity
@Table(name = "education_choice", schema = "underwriting")
public class EducationChoiceEntity {
    @Id @Column(name = "case_id") private UUID caseId;
    @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "mode", nullable = false) private String mode;
    @Column(name = "amount", nullable = false) private BigDecimal amount;
    @Column(name = "ptd", nullable = false) private boolean ptd;
    @Column(name = "ci", nullable = false) private boolean ci;
    @Column(name = "inflation_percent", nullable = false) private BigDecimal inflationPercent;
    @Column(name = "payout", nullable = false) private String payout;
    @Column(name = "instalment_years") private Integer instalmentYears;
    @Column(name = "instalment_frequency") private String instalmentFrequency;
    @Column(name = "recorded_by", nullable = false) private String recordedBy;
    @Column(name = "recorded_at", nullable = false) private Instant recordedAt = Instant.now();

    protected EducationChoiceEntity() {}

    public EducationChoiceEntity(UUID tenantId, UUID caseId) {
        this.tenantId = tenantId;
        this.caseId = caseId;
    }

    /** Takes a choice already normalised ({@link EducationChoice#normalised()}) and accepted by the pricer. */
    public void choose(EducationChoice choice, String recordedBy) {
        this.mode = choice.mode().name();
        this.amount = choice.amount();
        this.ptd = choice.ptd();
        this.ci = choice.ci();
        this.inflationPercent = choice.inflationPercent();
        this.payout = choice.payout().name();
        this.instalmentYears = choice.instalmentYears();
        this.instalmentFrequency = choice.instalmentFrequency() == null ? null : choice.instalmentFrequency().name();
        this.recordedBy = recordedBy;
        this.recordedAt = Instant.now();
    }

    public UUID getCaseId() { return caseId; }

    public EducationChoice toChoice() {
        return new EducationChoice(EducationQuoteInput.Mode.valueOf(mode), amount, ptd, ci, inflationPercent,
            EducationQuoteInput.Payout.valueOf(payout), instalmentYears,
            instalmentFrequency == null ? null : PayoutFrequency.valueOf(instalmentFrequency));
    }
}
