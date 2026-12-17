package tz.co.nlolo.lifeplatform.product.api;

import java.math.BigDecimal;

/**
 * An education-formula version's assumptions (BUMACO education cover, 2026-12-17): the workbook's Assumptions tab,
 * stored on the version so the actuary changes a figure without new code. Every rate is a PERCENT (9 = 9%), as
 * FrequencyLoading's are; only EducationPricer divides by 100. {@link #none()} for every other version.
 */
public record EducationBasis(
    boolean education,
    BigDecimal discountRatePercent, BigDecimal profitMarginPercent,
    BigDecimal initialExpense, BigDecimal monthlyAdminExpense, BigDecimal expenseInflationPercent,
    BigDecimal collectionExpensePercent,
    BigDecimal deathProbabilityPercent, BigDecimal ptdProbabilityPercent, BigDecimal ciProbabilityPercent,
    BigDecimal immediateBenefitPercent,
    BigDecimal savingsCommissionFirstYearPercent, BigDecimal savingsCommissionRenewalPercent,
    BigDecimal protectionCommissionFirstYearPercent, BigDecimal protectionCommissionRenewalPercent,
    BigDecimal capitalAllowancePercent, BigDecimal annuityCreditingRatePercent,
    boolean offersPtd, boolean offersCi, boolean offersInflation, boolean offersInstalments) {

    public static EducationBasis none() {
        return new EducationBasis(false, null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, false, false, false, false);
    }

    /** The workbook's provisional figures (Assumptions tab, "PROVISIONAL"): sample data only, never a live price. */
    public static EducationBasis bumacoSample() {
        return new EducationBasis(true, bd("9"), bd("5"), bd("25000"), bd("3000"), bd("5"), bd("1"),
            bd("0.89"), bd("0.2"), bd("0.3"), bd("75"), bd("2"), bd("0.5"), bd("15"), bd("5"), bd("0.1"), bd("7"),
            true, true, true, true);
    }

    private static BigDecimal bd(String v) { return new BigDecimal(v); }
}
