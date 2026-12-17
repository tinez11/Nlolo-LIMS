package tz.co.nlolo.lifeplatform.product.infrastructure;

import jakarta.validation.constraints.NotNull;
import tz.co.nlolo.lifeplatform.product.api.EducationBasis;

import java.math.BigDecimal;

/**
 * An education-formula version's assumptions on the publish body (BUMACO education cover, 2026-12-17). Present only on
 * an EDUCATION_SAVINGS version priced by the formula; every rate a percent (9 = 9%). The ranges are checked by
 * EducationBasisValidator, so the author reads one sentence naming the field rather than a bean-validation code.
 */
public record EducationRequest(
    @NotNull BigDecimal discountRatePercent, @NotNull BigDecimal profitMarginPercent,
    @NotNull BigDecimal initialExpense, @NotNull BigDecimal monthlyAdminExpense,
    @NotNull BigDecimal expenseInflationPercent, @NotNull BigDecimal collectionExpensePercent,
    @NotNull BigDecimal deathProbabilityPercent, @NotNull BigDecimal ptdProbabilityPercent,
    @NotNull BigDecimal ciProbabilityPercent, @NotNull BigDecimal immediateBenefitPercent,
    @NotNull BigDecimal savingsCommissionFirstYearPercent, @NotNull BigDecimal savingsCommissionRenewalPercent,
    @NotNull BigDecimal protectionCommissionFirstYearPercent, @NotNull BigDecimal protectionCommissionRenewalPercent,
    @NotNull BigDecimal capitalAllowancePercent, @NotNull BigDecimal annuityCreditingRatePercent,
    boolean offersPtd, boolean offersCi, boolean offersInflation, boolean offersInstalments) {

    EducationBasis toBasis() {
        return new EducationBasis(true, discountRatePercent, profitMarginPercent, initialExpense, monthlyAdminExpense,
            expenseInflationPercent, collectionExpensePercent, deathProbabilityPercent, ptdProbabilityPercent,
            ciProbabilityPercent, immediateBenefitPercent, savingsCommissionFirstYearPercent,
            savingsCommissionRenewalPercent, protectionCommissionFirstYearPercent, protectionCommissionRenewalPercent,
            capitalAllowancePercent, annuityCreditingRatePercent, offersPtd, offersCi, offersInflation, offersInstalments);
    }
}
