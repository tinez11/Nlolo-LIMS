package tz.co.nlolo.lifeplatform.product;

import org.junit.jupiter.api.Test;
import tz.co.nlolo.lifeplatform.product.api.AccumulationPlan;
import tz.co.nlolo.lifeplatform.product.api.BenefitCalculationMethod;
import tz.co.nlolo.lifeplatform.product.api.BenefitType;
import tz.co.nlolo.lifeplatform.product.api.BonusMethod;
import tz.co.nlolo.lifeplatform.product.api.BonusPlan;
import tz.co.nlolo.lifeplatform.product.api.CashValuePlan;
import tz.co.nlolo.lifeplatform.product.api.DepositPlan;
import tz.co.nlolo.lifeplatform.product.api.DepositRateRow;
import tz.co.nlolo.lifeplatform.product.api.ValueBasis;
import tz.co.nlolo.lifeplatform.product.api.EducationBasis;
import tz.co.nlolo.lifeplatform.product.api.EligibilityBounds;
import tz.co.nlolo.lifeplatform.product.api.FrequencyLoading;
import tz.co.nlolo.lifeplatform.product.api.InvalidProductVersionException;
import tz.co.nlolo.lifeplatform.product.api.PayoutAmountBasis;
import tz.co.nlolo.lifeplatform.product.api.PayoutKind;
import tz.co.nlolo.lifeplatform.product.api.PayoutPlan;
import tz.co.nlolo.lifeplatform.product.api.PayoutRowInput;
import tz.co.nlolo.lifeplatform.product.api.PayoutTerms;
import tz.co.nlolo.lifeplatform.product.api.ProductApi.BaseRateInput;
import tz.co.nlolo.lifeplatform.product.api.ProductApi.BenefitInput;
import tz.co.nlolo.lifeplatform.product.api.ProductApi.RatingFactorInput;
import tz.co.nlolo.lifeplatform.product.api.ProductCategory;
import tz.co.nlolo.lifeplatform.product.api.Sex;
import tz.co.nlolo.lifeplatform.product.api.SmokerStatus;
import tz.co.nlolo.lifeplatform.product.domain.EducationBasisValidator;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Publish rules for an education-formula version (BUMACO education cover, 2026-12-17). Pure: no container. */
class EducationBasisValidatorTest {

    private static final EducationBasis SAMPLE = EducationBasis.bumacoSample();
    private static final BigDecimal P75 = new BigDecimal("75");
    private static final List<BenefitInput> BENEFITS = List.of(
        new BenefitInput(BenefitType.DEATH, BenefitCalculationMethod.PERCENTAGE_OF_SUM_ASSURED, P75, null),
        new BenefitInput(BenefitType.DISABILITY, BenefitCalculationMethod.PERCENTAGE_OF_SUM_ASSURED, P75, null),
        new BenefitInput(BenefitType.CRITICAL_ILLNESS, BenefitCalculationMethod.PERCENTAGE_OF_SUM_ASSURED, P75, null));
    private static final PayoutRowInput MATURITY_100 =
        new PayoutRowInput(PayoutKind.MATURITY, null, null, PayoutAmountBasis.PERCENT_OF_SA, new BigDecimal("100"), null);
    private static final PayoutPlan PAYOUT = PayoutPlan.authored(new PayoutTerms(15, null, null, null), List.of(MATURITY_100));
    private static final EligibilityBounds BOUNDS = new EligibilityBounds(20, 55, 60, 240, null, null);

    /** Every argument at its valid value; each test changes one. */
    private record Shape(ProductCategory category, EducationBasis basis, List<BaseRateInput> baseRates,
                         List<RatingFactorInput> ratingTable, FrequencyLoading loading, CashValuePlan cashValue,
                         AccumulationPlan accumulation, DepositPlan deposit, BonusPlan bonus,
                         List<BenefitInput> benefits, PayoutPlan payout, EligibilityBounds bounds) {
        static Shape valid() {
            return new Shape(ProductCategory.EDUCATION_SAVINGS, SAMPLE, List.of(), List.of(), FrequencyLoading.none(),
                CashValuePlan.none(), AccumulationPlan.none(), DepositPlan.none(), BonusPlan.none(), BENEFITS, PAYOUT,
                BOUNDS);
        }
        void validate() {
            EducationBasisValidator.validate(category, basis, baseRates, ratingTable, loading, cashValue, accumulation,
                deposit, bonus, benefits, payout, bounds);
        }
        Shape withBasis(EducationBasis b) { return new Shape(category, b, baseRates, ratingTable, loading, cashValue, accumulation, deposit, bonus, benefits, payout, bounds); }
        Shape withBenefits(List<BenefitInput> b) { return new Shape(category, basis, baseRates, ratingTable, loading, cashValue, accumulation, deposit, bonus, b, payout, bounds); }
        Shape withPayout(PayoutPlan p) { return new Shape(category, basis, baseRates, ratingTable, loading, cashValue, accumulation, deposit, bonus, benefits, p, bounds); }
        Shape withBounds(EligibilityBounds b) { return new Shape(category, basis, baseRates, ratingTable, loading, cashValue, accumulation, deposit, bonus, benefits, payout, b); }
    }

    private static void refused(Shape shape, String message) {
        assertThatThrownBy(shape::validate).isInstanceOf(InvalidProductVersionException.class).hasMessageContaining(message);
    }

    /** The sample with one field replaced, by record-component order. */
    private static EducationBasis basisWith(int index, Object value) {
        Object[] f = {SAMPLE.education(), SAMPLE.discountRatePercent(), SAMPLE.profitMarginPercent(),
            SAMPLE.initialExpense(), SAMPLE.monthlyAdminExpense(), SAMPLE.expenseInflationPercent(),
            SAMPLE.collectionExpensePercent(), SAMPLE.deathProbabilityPercent(), SAMPLE.ptdProbabilityPercent(),
            SAMPLE.ciProbabilityPercent(), SAMPLE.immediateBenefitPercent(), SAMPLE.savingsCommissionFirstYearPercent(),
            SAMPLE.savingsCommissionRenewalPercent(), SAMPLE.protectionCommissionFirstYearPercent(),
            SAMPLE.protectionCommissionRenewalPercent(), SAMPLE.capitalAllowancePercent(),
            SAMPLE.annuityCreditingRatePercent(), SAMPLE.offersPtd(), SAMPLE.offersCi(), SAMPLE.offersInflation(),
            SAMPLE.offersInstalments()};
        f[index] = value;
        return new EducationBasis((Boolean) f[0], (BigDecimal) f[1], (BigDecimal) f[2], (BigDecimal) f[3],
            (BigDecimal) f[4], (BigDecimal) f[5], (BigDecimal) f[6], (BigDecimal) f[7], (BigDecimal) f[8],
            (BigDecimal) f[9], (BigDecimal) f[10], (BigDecimal) f[11], (BigDecimal) f[12], (BigDecimal) f[13],
            (BigDecimal) f[14], (BigDecimal) f[15], (BigDecimal) f[16], (Boolean) f[17], (Boolean) f[18],
            (Boolean) f[19], (Boolean) f[20]);
    }

    @Test
    void theSampleShapeIsAccepted() {
        assertThatCode(() -> Shape.valid().validate()).doesNotThrowAnyException();
    }

    @Test
    void anOrdinaryVersionIsNeverChecked() {
        Shape s = Shape.valid();
        assertThatCode(() -> new Shape(ProductCategory.TERM_LIFE, EducationBasis.none(), List.of(), List.of(),
            FrequencyLoading.none(), CashValuePlan.none(), AccumulationPlan.none(), DepositPlan.none(), BonusPlan.none(),
            List.of(), PayoutPlan.none(), s.bounds()).validate()).doesNotThrowAnyException();
        assertThatCode(() -> s.withBasis(EducationBasis.none()).validate()).doesNotThrowAnyException();
    }

    @Test
    void onlyAnEducationProductTakesTheFormula() {
        Shape s = Shape.valid();
        refused(new Shape(ProductCategory.ENDOWMENT, s.basis(), s.baseRates(), s.ratingTable(), s.loading(),
                s.cashValue(), s.accumulation(), s.deposit(), s.bonus(), s.benefits(), s.payout(), s.bounds()),
            "Only an education product can be priced by the education formula");
    }

    @Test
    void whatTheFormulaNeverReadsIsRefused() {
        Shape s = Shape.valid();
        refused(new Shape(s.category(), s.basis(), List.of(new BaseRateInput(20, 55, Sex.MALE, SmokerStatus.NON_SMOKER,
                new BigDecimal("2"))), s.ratingTable(), s.loading(), s.cashValue(), s.accumulation(), s.deposit(),
                s.bonus(), s.benefits(), s.payout(), s.bounds()),
            "carries no rate table or rating factors");
        refused(new Shape(s.category(), s.basis(), s.baseRates(), s.ratingTable(),
                new FrequencyLoading(new BigDecimal("5"), BigDecimal.ZERO), s.cashValue(), s.accumulation(), s.deposit(),
                s.bonus(), s.benefits(), s.payout(), s.bounds()),
            "carries no instalment loadings");
        refused(new Shape(s.category(), s.basis(), s.baseRates(), s.ratingTable(), s.loading(),
                new CashValuePlan("ACT-1", null, null, null, List.of()), s.accumulation(), s.deposit(), s.bonus(),
                s.benefits(), s.payout(), s.bounds()),
            "has no surrender values");
        refused(new Shape(s.category(), s.basis(), s.baseRates(), s.ratingTable(), s.loading(), s.cashValue(),
                new AccumulationPlan(ValueBasis.ACCOUNT, null, null, List.of()), s.deposit(), s.bonus(),
                s.benefits(), s.payout(), s.bounds()),
            "is not an account");
        refused(new Shape(s.category(), s.basis(), s.baseRates(), s.ratingTable(), s.loading(), s.cashValue(),
                s.accumulation(), new DepositPlan(List.of(new DepositRateRow(new BigDecimal("1000"), 12, new BigDecimal("8")))),
                s.bonus(), s.benefits(), s.payout(), s.bounds()),
            "is not a deposit");
        refused(new Shape(s.category(), s.basis(), s.baseRates(), s.ratingTable(), s.loading(), s.cashValue(),
                s.accumulation(), s.deposit(), new BonusPlan(true, BonusMethod.SIMPLE, false, null, List.of()),
                s.benefits(), s.payout(), s.bounds()),
            "earns no bonuses");
        refused(s.withPayout(PayoutPlan.authored(new PayoutTerms(15, null, null, new BigDecimal("100")),
                List.of(MATURITY_100))),
            "not a return of premiums");
    }

    @Test
    void ratesOutOfRangeAreRefusedByName() {
        refused(Shape.valid().withBasis(basisWith(1, BigDecimal.ZERO)), "The discount rate must be above 0% and at most 50%");
        refused(Shape.valid().withBasis(basisWith(2, new BigDecimal("50"))), "The profit margin");
        refused(Shape.valid().withBasis(basisWith(3, new BigDecimal("-1"))), "The set-up cost");
        refused(Shape.valid().withBasis(basisWith(7, BigDecimal.ZERO)), "The death probability");
        refused(Shape.valid().withBasis(basisWith(8, BigDecimal.ZERO)), "The disability probability");
        refused(Shape.valid().withBasis(basisWith(10, new BigDecimal("101"))), "The immediate benefit");
        refused(Shape.valid().withBasis(basisWith(13, new BigDecimal("101"))), "The first-year protection commission");
        refused(Shape.valid().withBasis(basisWith(16, null)), "The instalment interest rate");
    }

    @Test
    void theBenefitsMustMatchTheImmediateBenefit() {
        Shape s = Shape.valid();
        refused(s.withBenefits(List.of(BENEFITS.get(1), BENEFITS.get(2))), "The death benefit must be 75% of the sum insured");
        refused(s.withBenefits(List.of(
                new BenefitInput(BenefitType.DEATH, BenefitCalculationMethod.SUM_ASSURED), BENEFITS.get(1), BENEFITS.get(2))),
            "The death benefit must be 75% of the sum insured");
        // Offered but missing.
        refused(s.withBenefits(List.of(BENEFITS.get(0), BENEFITS.get(2))), "disability benefit");
        // Not offered but present.
        refused(s.withBasis(basisWith(18, false)), "critical illness benefit");
        refused(s.withBenefits(List.of(BENEFITS.get(0), BENEFITS.get(1), BENEFITS.get(2),
                new BenefitInput(BenefitType.MATURITY, BenefitCalculationMethod.SUM_ASSURED))),
            "benefits are death, and disability or critical illness when offered");
    }

    @Test
    void theFundIsPaidByOneMaturityRowAt100() {
        Shape s = Shape.valid();
        refused(s.withPayout(PayoutPlan.authored(new PayoutTerms(15, null, null, null),
                List.of(new PayoutRowInput(PayoutKind.MATURITY, null, null, PayoutAmountBasis.PERCENT_OF_SA, new BigDecimal("90"), null)))),
            "one maturity row at 100%");
        refused(s.withPayout(PayoutPlan.none()), "one maturity row at 100%");
    }

    @Test
    void theTermIsInWholeYearsUpTo20() {
        Shape s = Shape.valid();
        refused(s.withBounds(new EligibilityBounds(20, 55, 66, 240, null, null)), "whole years, up to 20");
        refused(s.withBounds(new EligibilityBounds(20, 55, 60, 252, null, null)), "whole years, up to 20");
        refused(s.withBounds(new EligibilityBounds(20, 55, null, 240, null, null)), "whole years, up to 20");
        refused(s.withBounds(new EligibilityBounds(null, 55, 60, 240, null, null)), "entry ages");
    }
}
