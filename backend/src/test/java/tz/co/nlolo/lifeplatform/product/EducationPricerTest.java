package tz.co.nlolo.lifeplatform.product;

import org.junit.jupiter.api.Test;
import tz.co.nlolo.lifeplatform.product.api.EducationBasis;
import tz.co.nlolo.lifeplatform.product.api.EducationQuote;
import tz.co.nlolo.lifeplatform.product.api.EducationQuoteInput;
import tz.co.nlolo.lifeplatform.product.api.EducationQuoteInput.Channel;
import tz.co.nlolo.lifeplatform.product.api.EducationQuoteInput.Mode;
import tz.co.nlolo.lifeplatform.product.api.EducationQuoteInput.Payout;
import tz.co.nlolo.lifeplatform.product.api.EducationQuoteRefusedException;
import tz.co.nlolo.lifeplatform.product.api.EligibilityBounds;
import tz.co.nlolo.lifeplatform.product.api.PayoutFrequency;
import tz.co.nlolo.lifeplatform.product.api.PremiumFrequency;
import tz.co.nlolo.lifeplatform.product.domain.EducationPricer;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The BUMACO workbook, reproduced to the cent (Customer Quote tab). */
class EducationPricerTest {

    private static final EducationBasis BASIS = EducationBasis.bumacoSample();
    private static final EligibilityBounds BOUNDS = new EligibilityBounds(20, 55, 60, 240, null, null);

    private static EducationQuoteInput target(String amount, int years, Payout payout, Integer instYears) {
        return new EducationQuoteInput(Mode.TARGET, new BigDecimal(amount), years, PremiumFrequency.MONTHLY,
            Channel.AGENT, false, false, null, payout, instYears, instYears == null ? null : PayoutFrequency.ANNUAL);
    }

    @Test
    void theWorkbookSampleIsReproducedToTheCent() {
        EducationQuote q = EducationPricer.quote(BASIS, BOUNDS, target("100000000", 5, Payout.INSTALMENTS, 4), 30);

        assertThat(q.premium()).isEqualByComparingTo("1496276.53");
        assertThat(q.savingsComponent()).isEqualByComparingTo("1418251.63");
        assertThat(q.deathComponent()).isEqualByComparingTo("59537.57");
        assertThat(q.ptdComponent()).isEqualByComparingTo("0.00");
        assertThat(q.ciComponent()).isEqualByComparingTo("0.00");
        // The balancing part: the sheet shows 18,487.34 unrounded; rounded parts must still add up to the premium.
        assertThat(q.otherCosts()).isEqualByComparingTo("18487.33");
        assertThat(q.annualPremium()).isEqualByComparingTo("17955318.36");
        assertThat(q.totalContributions()).isEqualByComparingTo("89776591.80");
        assertThat(q.immediateBenefit()).isEqualByComparingTo("75000000.00");
        assertThat(q.maturityFund()).isEqualByComparingTo("100000000.00");
        assertThat(q.instalmentAmount()).isEqualByComparingTo("27591412.77");
        assertThat(q.instalmentCount()).isEqualTo(4);
        // What is actually paid: four rounded instalments (the sheet's unrounded total is 110,365,651.09).
        assertThat(q.totalMaturityPayments()).isEqualByComparingTo("110365651.08");
        assertThat(q.additionalInterest()).isEqualByComparingTo("10365651.08");
        assertThat(q.pvProfit()).isEqualByComparingTo("3586459.08");
        assertThat(q.pvProfitMarginPercent()).isEqualByComparingTo("5.0000");
    }

    /**
     * The user's own run of the workbook (2026-12-18): a target of 5,000,000, otherwise the sheet's defaults. The
     * fixed costs do not scale with the target, so this checks them apart from the 100,000,000 sample above.
     */
    @Test
    void theUsersFiveMillionTargetMatchesTheWorkbook() {
        EducationQuote q = EducationPricer.quote(BASIS, BOUNDS, target("5000000", 5, Payout.INSTALMENTS, 4), 30);

        assertThat(q.premium()).isEqualByComparingTo("78819.27");
        assertThat(q.savingsComponent()).isEqualByComparingTo("70912.58");
        assertThat(q.deathComponent()).isEqualByComparingTo("2976.88");
        assertThat(q.otherCosts()).isEqualByComparingTo("4929.81");
        assertThat(q.immediateBenefit()).isEqualByComparingTo("3750000.00");
        assertThat(q.maturityFund()).isEqualByComparingTo("5000000.00");
        // The sheet multiplies the unrounded premium (945,831.21 and 4,729,156.06); what is billed is the rounded one.
        assertThat(q.annualPremium()).isEqualByComparingTo("945831.24");
        assertThat(q.totalContributions()).isEqualByComparingTo("4729156.20");
        // The agent's pay on each payment, at the rates the premium was priced with (2026-12-18): 2% of 78,819.27 plus
        // (15% - 2%) of 5,000,000 x 0.89% / 12 in year one; 0.5% plus (5% - 0.5%) of the same after.
        assertThat(q.commissionFirstYear()).isEqualByComparingTo("2058.47");
        assertThat(q.commissionRenewal()).isEqualByComparingTo("560.97");
    }

    @Test
    void aDirectSaleCarriesNoAgentCommission() {
        EducationQuote q =EducationPricer.quote(BASIS, BOUNDS, new EducationQuoteInput(Mode.TARGET,
            new BigDecimal("5000000"), 5, PremiumFrequency.MONTHLY, Channel.DIRECT, false, false, BigDecimal.ZERO,
            Payout.INSTALMENTS, 4, PayoutFrequency.ANNUAL), 30);

        assertThat(q.premium()).isEqualByComparingTo("77840.58");
        assertThat(q.commissionFirstYear()).isZero();
        assertThat(q.commissionRenewal()).isZero();
    }

    @Test
    void ridersAndInflationArePricedOnlyWhenChosen() {
        EducationQuote q = EducationPricer.quote(BASIS, BOUNDS, new EducationQuoteInput(Mode.TARGET,
            new BigDecimal("50000000"), 10, PremiumFrequency.MONTHLY, Channel.AGENT, true, true, new BigDecimal("3"),
            Payout.LUMP_SUM, null, null), 30);

        assertThat(q.premium()).isEqualByComparingTo("458927.58");
        assertThat(q.savingsComponent()).isEqualByComparingTo("399714.38");
        assertThat(q.deathComponent()).isEqualByComparingTo("29719.92");
        assertThat(q.ptdComponent()).isEqualByComparingTo("6655.53");
        assertThat(q.ciComponent()).isEqualByComparingTo("9988.29");
        assertThat(q.otherCosts()).isEqualByComparingTo("12849.46");
        assertThat(q.maturityFund()).isEqualByComparingTo("67195818.97");
        assertThat(q.immediateBenefit()).isEqualByComparingTo("37500000.00");
        assertThat(q.instalmentAmount()).isNull();
        assertThat(q.totalMaturityPayments()).isEqualByComparingTo("67195818.97");
        assertThat(q.pvProfitMarginPercent()).isEqualByComparingTo("5.0000");
    }

    @Test
    void aBudgetSolvesTheTarget() {
        EducationQuote q = EducationPricer.quote(BASIS, BOUNDS, new EducationQuoteInput(Mode.BUDGET,
            new BigDecimal("500000"), 5, PremiumFrequency.MONTHLY, Channel.AGENT, false, false, null,
            Payout.LUMP_SUM, null, null), 30);

        assertThat(q.premium()).isEqualByComparingTo("500000.00");
        assertThat(q.originalSumAssured()).isEqualByComparingTo("32416457.78");
        assertThat(q.immediateBenefit()).isEqualByComparingTo("24312343.34");
    }

    @Test
    void aDirectSalePaysNoCommission() {
        // Exact figures from the plan's replica (review 2026-12-17); to be confirmed in Excel (Task 6).
        EducationQuote agent = EducationPricer.quote(BASIS, BOUNDS, target("100000000", 5, Payout.LUMP_SUM, null), 30);
        EducationQuote direct = EducationPricer.quote(BASIS, BOUNDS, new EducationQuoteInput(Mode.TARGET,
            new BigDecimal("100000000"), 5, PremiumFrequency.MONTHLY, Channel.DIRECT, false, false, null,
            Payout.LUMP_SUM, null, null), 30);
        assertThat(agent.premium()).isEqualByComparingTo("1533636.12");
        assertThat(direct.premium()).isEqualByComparingTo("1514453.23");
    }

    @Test
    void theBalancingPartStaysWithinACentOfTheSheet() {
        // otherCosts is premium minus the four rounded parts; the sheet's own (N + SA(R+S))/L is 18,487.3379.
        // An independent figure, so a wrong savings or death part cannot hide inside the balance.
        EducationQuote q = EducationPricer.quote(BASIS, BOUNDS, target("100000000", 5, Payout.INSTALMENTS, 4), 30);
        assertThat(q.otherCosts().subtract(new BigDecimal("18487.3379")).abs()).isLessThanOrEqualTo(new BigDecimal("0.01"));
    }

    @Test
    void aBudgetTargetOutsideTheVersionsLimitsIsRefused() {
        EligibilityBounds capped = new EligibilityBounds(20, 55, 60, 240, null, new BigDecimal("10000000"));
        assertThatThrownBy(() -> EducationPricer.quote(BASIS, capped, new EducationQuoteInput(Mode.BUDGET,
                new BigDecimal("500000"), 5, PremiumFrequency.MONTHLY, Channel.AGENT, false, false, null,
                Payout.LUMP_SUM, null, null), 30))
            .isInstanceOf(EducationQuoteRefusedException.class).hasMessageContaining("largest education target");
    }

    // Added once the user sends the Excel figures (Task 6): one QUARTERLY + DIRECT + SEMI_ANNUAL-instalment case,
    // asserting premium, instalment and margin exactly as Excel shows them.

    @Test
    void refusesWhatTheVersionDoesNotSell() {
        assertThatThrownBy(() -> EducationPricer.quote(BASIS, BOUNDS, target("100000000", 5, Payout.LUMP_SUM, null), 19))
            .isInstanceOf(EducationQuoteRefusedException.class).hasMessageContaining("20 to 55");
        assertThatThrownBy(() -> EducationPricer.quote(BASIS, BOUNDS, target("100000000", 21, Payout.LUMP_SUM, null), 30))
            .isInstanceOf(EducationQuoteRefusedException.class).hasMessageContaining("5 to 20 years");
        assertThatThrownBy(() -> EducationPricer.quote(BASIS, BOUNDS, new EducationQuoteInput(Mode.TARGET,
                new BigDecimal("100000000"), 5, PremiumFrequency.SINGLE, Channel.AGENT, false, false, null,
                Payout.LUMP_SUM, null, null), 30))
            .isInstanceOf(EducationQuoteRefusedException.class).hasMessageContaining("monthly, quarterly or yearly");
        assertThatThrownBy(() -> EducationPricer.quote(BASIS, BOUNDS, target("100000000", 5, Payout.INSTALMENTS, null), 30))
            .isInstanceOf(EducationQuoteRefusedException.class).hasMessageContaining("how many years");
        assertThatThrownBy(() -> EducationPricer.quote(BASIS, BOUNDS, new EducationQuoteInput(Mode.BUDGET,
                new BigDecimal("1000"), 5, PremiumFrequency.MONTHLY, Channel.AGENT, false, false, null,
                Payout.LUMP_SUM, null, null), 30))
            .isInstanceOf(EducationQuoteRefusedException.class).hasMessageContaining("fixed costs");
        EducationBasis noCi = new EducationBasis(true, BASIS.discountRatePercent(), BASIS.profitMarginPercent(),
            BASIS.initialExpense(), BASIS.monthlyAdminExpense(), BASIS.expenseInflationPercent(),
            BASIS.collectionExpensePercent(), BASIS.deathProbabilityPercent(), BASIS.ptdProbabilityPercent(),
            BASIS.ciProbabilityPercent(), BASIS.immediateBenefitPercent(), BASIS.savingsCommissionFirstYearPercent(),
            BASIS.savingsCommissionRenewalPercent(), BASIS.protectionCommissionFirstYearPercent(),
            BASIS.protectionCommissionRenewalPercent(), BASIS.capitalAllowancePercent(),
            BASIS.annuityCreditingRatePercent(), true, false, true, true);
        assertThatThrownBy(() -> EducationPricer.quote(noCi, BOUNDS, new EducationQuoteInput(Mode.TARGET,
                new BigDecimal("100000000"), 5, PremiumFrequency.MONTHLY, Channel.AGENT, false, true, null,
                Payout.LUMP_SUM, null, null), 30))
            .isInstanceOf(EducationQuoteRefusedException.class).hasMessageContaining("critical illness");
        assertThatThrownBy(() -> EducationPricer.quote(EducationBasis.none(), BOUNDS,
                target("100000000", 5, Payout.LUMP_SUM, null), 30))
            .isInstanceOf(EducationQuoteRefusedException.class).hasMessageContaining("not priced by the education formula");
    }
}
