package tz.co.nlolo.lifeplatform.product.domain;

import tz.co.nlolo.lifeplatform.product.api.AccumulationPlan;
import tz.co.nlolo.lifeplatform.product.api.BenefitCalculationMethod;
import tz.co.nlolo.lifeplatform.product.api.BenefitType;
import tz.co.nlolo.lifeplatform.product.api.BonusPlan;
import tz.co.nlolo.lifeplatform.product.api.CashValuePlan;
import tz.co.nlolo.lifeplatform.product.api.DepositPlan;
import tz.co.nlolo.lifeplatform.product.api.EducationBasis;
import tz.co.nlolo.lifeplatform.product.api.EligibilityBounds;
import tz.co.nlolo.lifeplatform.product.api.FrequencyLoading;
import tz.co.nlolo.lifeplatform.product.api.InvalidProductVersionException;
import tz.co.nlolo.lifeplatform.product.api.PayoutAmountBasis;
import tz.co.nlolo.lifeplatform.product.api.PayoutKind;
import tz.co.nlolo.lifeplatform.product.api.PayoutPlan;
import tz.co.nlolo.lifeplatform.product.api.PayoutRowInput;
import tz.co.nlolo.lifeplatform.product.api.ProductApi;
import tz.co.nlolo.lifeplatform.product.api.ProductCategory;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * An education-formula version's terms (BUMACO education cover, 2026-12-17), refused at publish in words the console
 * mirrors. The formula is the whole price and the whole benefit: anything else a version could carry -- a rate table,
 * a loading, surrender values, an account, bonuses -- would be read by nothing, so it is refused rather than ignored.
 */
public final class EducationBasisValidator {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal FIFTY = BigDecimal.valueOf(50);

    private EducationBasisValidator() {}

    public static void validate(ProductCategory category, EducationBasis basis,
                                List<ProductApi.BaseRateInput> baseRates, List<ProductApi.RatingFactorInput> ratingTable,
                                FrequencyLoading frequencyLoading, CashValuePlan cashValue,
                                AccumulationPlan accumulationPlan, DepositPlan depositPlan, BonusPlan bonusPlan,
                                List<ProductApi.BenefitInput> benefits, PayoutPlan payoutPlan, EligibilityBounds bounds) {
        if (basis == null || !basis.education()) {
            return;
        }
        if (category != ProductCategory.EDUCATION_SAVINGS) {
            throw refused("Only an education product can be priced by the education formula");
        }
        checkNothingUnread(baseRates, ratingTable, frequencyLoading, cashValue, accumulationPlan, depositPlan, bonusPlan,
            payoutPlan);
        checkRates(basis);
        checkBenefits(basis, benefits);
        checkPayout(payoutPlan);
        checkBounds(bounds);
    }

    private static void checkNothingUnread(List<ProductApi.BaseRateInput> baseRates,
                                           List<ProductApi.RatingFactorInput> ratingTable,
                                           FrequencyLoading loading, CashValuePlan cashValue,
                                           AccumulationPlan accumulation, DepositPlan deposit, BonusPlan bonus,
                                           PayoutPlan payout) {
        if ((baseRates != null && !baseRates.isEmpty()) || (ratingTable != null && !ratingTable.isEmpty())) {
            throw refused("An education-formula version is priced by its assumptions; it carries no rate table or rating factors");
        }
        if (loading != null && (nonZero(loading.monthlyPercent()) || nonZero(loading.quarterlyPercent()))) {
            throw refused("An education-formula version carries no instalment loadings; the formula prices each frequency itself");
        }
        if (cashValue != null && cashValue.isPresent()) {
            throw refused("An education-formula version has no surrender values: the actuary's model has none");
        }
        if (accumulation != null && accumulation.isAccount()) {
            throw refused("An education-formula version is not an account; remove the account terms");
        }
        if (deposit != null && deposit.isDeposit()) {
            throw refused("An education-formula version is not a deposit; remove the deposit rates");
        }
        if (bonus != null && bonus.participating()) {
            throw refused("An education-formula version earns no bonuses; make it non-participating");
        }
        if (payout != null && payout.terms() != null && payout.terms().deathBenefitPremiumPercent() != null) {
            throw refused("An education-formula version pays the immediate benefit on death, not a return of premiums");
        }
    }

    private static void checkRates(EducationBasis b) {
        range(b.discountRatePercent(), false, FIFTY, true, "The discount rate must be above 0% and at most 50%");
        range(b.profitMarginPercent(), true, FIFTY, false, "The profit margin must be at least 0% and below 50%");
        atLeastZero(b.initialExpense(), "The set-up cost must be zero or more");
        atLeastZero(b.monthlyAdminExpense(), "The monthly admin cost must be zero or more");
        range(b.expenseInflationPercent(), true, HUNDRED, true, "The yearly cost growth must be between 0% and 100%");
        range(b.collectionExpensePercent(), true, HUNDRED, true, "The collection cost must be between 0% and 100%");
        range(b.deathProbabilityPercent(), false, HUNDRED, false, "The death probability must be above 0% and below 100%");
        range(b.ptdProbabilityPercent(), !b.offersPtd(), HUNDRED, false, b.offersPtd()
            ? "The disability probability must be above 0% and below 100% when disability cover is offered"
            : "The disability probability must be at least 0% and below 100%");
        range(b.ciProbabilityPercent(), !b.offersCi(), HUNDRED, false, b.offersCi()
            ? "The critical illness probability must be above 0% and below 100% when critical illness cover is offered"
            : "The critical illness probability must be at least 0% and below 100%");
        range(b.immediateBenefitPercent(), false, HUNDRED, true, "The immediate benefit must be above 0% and at most 100%");
        range(b.savingsCommissionFirstYearPercent(), true, HUNDRED, true, "The first-year savings commission must be between 0% and 100%");
        range(b.savingsCommissionRenewalPercent(), true, HUNDRED, true, "The renewal savings commission must be between 0% and 100%");
        range(b.protectionCommissionFirstYearPercent(), true, HUNDRED, true, "The first-year protection commission must be between 0% and 100%");
        range(b.protectionCommissionRenewalPercent(), true, HUNDRED, true, "The renewal protection commission must be between 0% and 100%");
        range(b.capitalAllowancePercent(), true, HUNDRED, true, "The capital allowance must be between 0% and 100%");
        range(b.annuityCreditingRatePercent(), true, FIFTY, true, "The instalment interest rate must be between 0% and 50%");
    }

    private static void checkBenefits(EducationBasis basis, List<ProductApi.BenefitInput> benefits) {
        List<ProductApi.BenefitInput> rows = benefits != null ? benefits : List.of();
        for (ProductApi.BenefitInput row : rows) {
            if (row.benefitType() != BenefitType.DEATH && row.benefitType() != BenefitType.DISABILITY
                    && row.benefitType() != BenefitType.CRITICAL_ILLNESS) {
                throw refused("An education-formula version's benefits are death, and disability or critical illness"
                    + " when offered; the education fund is paid by the maturity row");
            }
        }
        String percent = basis.immediateBenefitPercent().stripTrailingZeros().toPlainString();
        if (!atImmediatePercent(find(rows, BenefitType.DEATH), basis)) {
            throw refused("The death benefit must be " + percent + "% of the sum insured, the same as the immediate benefit");
        }
        checkRider(rows, BenefitType.DISABILITY, basis.offersPtd(), basis, "disability", percent);
        checkRider(rows, BenefitType.CRITICAL_ILLNESS, basis.offersCi(), basis, "critical illness", percent);
    }

    private static void checkRider(List<ProductApi.BenefitInput> rows, BenefitType type, boolean offered,
                                   EducationBasis basis, String label, String percent) {
        Optional<ProductApi.BenefitInput> row = find(rows, type);
        if (offered && !atImmediatePercent(row, basis)) {
            throw refused("The " + label + " benefit must be " + percent + "% of the sum insured when " + label
                + " cover is offered");
        }
        if (!offered && row.isPresent()) {
            throw refused("The " + label + " benefit is listed, but " + label + " cover is not offered; remove it or offer it");
        }
    }

    private static Optional<ProductApi.BenefitInput> find(List<ProductApi.BenefitInput> rows, BenefitType type) {
        return rows.stream().filter(r -> r.benefitType() == type).findFirst();
    }

    private static boolean atImmediatePercent(Optional<ProductApi.BenefitInput> row, EducationBasis basis) {
        return row.isPresent()
            && row.get().calculationMethod() == BenefitCalculationMethod.PERCENTAGE_OF_SUM_ASSURED
            && row.get().percent() != null
            && row.get().percent().compareTo(basis.immediateBenefitPercent()) == 0;
    }

    private static void checkPayout(PayoutPlan payout) {
        List<PayoutRowInput> rows = payout != null ? payout.rows() : List.of();
        boolean one = rows.size() == 1
            && rows.get(0).kind() == PayoutKind.MATURITY
            && rows.get(0).amountBasis() == PayoutAmountBasis.PERCENT_OF_SA
            && rows.get(0).amountValue() != null
            && rows.get(0).amountValue().compareTo(HUNDRED) == 0;
        if (!one) {
            throw refused("An education-formula version pays its fund at maturity: one maturity row at 100%");
        }
    }

    private static void checkBounds(EligibilityBounds bounds) {
        if (bounds == null || bounds.minEntryAge() == null || bounds.maxEntryAge() == null) {
            throw refused("An education-formula version must give the parent's entry ages");
        }
        Integer min = bounds.minTermMonths();
        Integer max = bounds.maxTermMonths();
        if (min == null || max == null || min % 12 != 0 || max % 12 != 0 || min < 12 || max > 240) {
            throw refused("The term must be set in whole years, up to 20");
        }
    }

    private static void range(BigDecimal value, boolean zeroAllowed, BigDecimal max, boolean maxAllowed, String message) {
        if (value == null
                || (zeroAllowed ? value.signum() < 0 : value.signum() <= 0)
                || (maxAllowed ? value.compareTo(max) > 0 : value.compareTo(max) >= 0)) {
            throw refused(message);
        }
    }

    private static void atLeastZero(BigDecimal value, String message) {
        if (value == null || value.signum() < 0) {
            throw refused(message);
        }
    }

    private static boolean nonZero(BigDecimal value) {
        return value != null && value.signum() != 0;
    }

    private static InvalidProductVersionException refused(String message) {
        return new InvalidProductVersionException(message);
    }
}
