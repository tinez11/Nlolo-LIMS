package tz.co.nlolo.lifeplatform.product.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import tz.co.nlolo.lifeplatform.product.api.EducationBasis;

import java.math.BigDecimal;
import java.util.UUID;

/** An education-formula version's assumptions (V36). Absent for every other version. */
@Entity
@Table(name = "education_terms", schema = "product")
public class EducationTermsEntity {
    @Id @Column(name = "product_version_id") private UUID productVersionId;
    @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "discount_rate_percent", nullable = false) private BigDecimal discountRatePercent;
    @Column(name = "profit_margin_percent", nullable = false) private BigDecimal profitMarginPercent;
    @Column(name = "initial_expense", nullable = false) private BigDecimal initialExpense;
    @Column(name = "monthly_admin_expense", nullable = false) private BigDecimal monthlyAdminExpense;
    @Column(name = "expense_inflation_percent", nullable = false) private BigDecimal expenseInflationPercent;
    @Column(name = "collection_expense_percent", nullable = false) private BigDecimal collectionExpensePercent;
    @Column(name = "death_probability_percent", nullable = false) private BigDecimal deathProbabilityPercent;
    @Column(name = "ptd_probability_percent", nullable = false) private BigDecimal ptdProbabilityPercent;
    @Column(name = "ci_probability_percent", nullable = false) private BigDecimal ciProbabilityPercent;
    @Column(name = "immediate_benefit_percent", nullable = false) private BigDecimal immediateBenefitPercent;
    @Column(name = "savings_commission_first_year_percent", nullable = false) private BigDecimal savingsCommissionFirstYearPercent;
    @Column(name = "savings_commission_renewal_percent", nullable = false) private BigDecimal savingsCommissionRenewalPercent;
    @Column(name = "protection_commission_first_year_percent", nullable = false) private BigDecimal protectionCommissionFirstYearPercent;
    @Column(name = "protection_commission_renewal_percent", nullable = false) private BigDecimal protectionCommissionRenewalPercent;
    @Column(name = "capital_allowance_percent", nullable = false) private BigDecimal capitalAllowancePercent;
    @Column(name = "annuity_crediting_rate_percent", nullable = false) private BigDecimal annuityCreditingRatePercent;
    @Column(name = "offers_ptd", nullable = false) private boolean offersPtd;
    @Column(name = "offers_ci", nullable = false) private boolean offersCi;
    @Column(name = "offers_inflation", nullable = false) private boolean offersInflation;
    @Column(name = "offers_instalments", nullable = false) private boolean offersInstalments;

    protected EducationTermsEntity() {}

    public EducationTermsEntity(UUID tenantId, UUID productVersionId, EducationBasis b) {
        this.tenantId = tenantId;
        this.productVersionId = productVersionId;
        this.discountRatePercent = b.discountRatePercent();
        this.profitMarginPercent = b.profitMarginPercent();
        this.initialExpense = b.initialExpense();
        this.monthlyAdminExpense = b.monthlyAdminExpense();
        this.expenseInflationPercent = b.expenseInflationPercent();
        this.collectionExpensePercent = b.collectionExpensePercent();
        this.deathProbabilityPercent = b.deathProbabilityPercent();
        this.ptdProbabilityPercent = b.ptdProbabilityPercent();
        this.ciProbabilityPercent = b.ciProbabilityPercent();
        this.immediateBenefitPercent = b.immediateBenefitPercent();
        this.savingsCommissionFirstYearPercent = b.savingsCommissionFirstYearPercent();
        this.savingsCommissionRenewalPercent = b.savingsCommissionRenewalPercent();
        this.protectionCommissionFirstYearPercent = b.protectionCommissionFirstYearPercent();
        this.protectionCommissionRenewalPercent = b.protectionCommissionRenewalPercent();
        this.capitalAllowancePercent = b.capitalAllowancePercent();
        this.annuityCreditingRatePercent = b.annuityCreditingRatePercent();
        this.offersPtd = b.offersPtd();
        this.offersCi = b.offersCi();
        this.offersInflation = b.offersInflation();
        this.offersInstalments = b.offersInstalments();
    }

    public EducationBasis toBasis() {
        return new EducationBasis(true, discountRatePercent, profitMarginPercent, initialExpense, monthlyAdminExpense,
            expenseInflationPercent, collectionExpensePercent, deathProbabilityPercent, ptdProbabilityPercent,
            ciProbabilityPercent, immediateBenefitPercent, savingsCommissionFirstYearPercent,
            savingsCommissionRenewalPercent, protectionCommissionFirstYearPercent, protectionCommissionRenewalPercent,
            capitalAllowancePercent, annuityCreditingRatePercent, offersPtd, offersCi, offersInflation, offersInstalments);
    }
}
