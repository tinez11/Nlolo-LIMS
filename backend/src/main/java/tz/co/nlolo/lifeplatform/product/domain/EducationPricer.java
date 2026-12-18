package tz.co.nlolo.lifeplatform.product.domain;

import tz.co.nlolo.lifeplatform.product.api.EducationBasis;
import tz.co.nlolo.lifeplatform.product.api.EducationQuote;
import tz.co.nlolo.lifeplatform.product.api.EducationQuoteInput;
import tz.co.nlolo.lifeplatform.product.api.EducationQuoteRefusedException;
import tz.co.nlolo.lifeplatform.product.api.EligibilityBounds;
import tz.co.nlolo.lifeplatform.product.api.PremiumFrequency;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * The one education-formula pricer (BUMACO education cover, 2026-12-17): the workbook's Assumptions, Cash Flow and
 * Annuity Schedule tabs, month by month. Quotes, issuance and every document price on it, so an illustration and the
 * policy can never differ. Pure and static: tested in milliseconds against the workbook's own figures.
 *
 * <p>Timing is the workbook's: premiums at the START of each payment interval, claims at month-end, a constant
 * monthly hazard -ln(1-q)/12 per event, and only the first insured event pays (death, then PTD and CI if chosen).
 * The education fund is paid at maturity as a lump sum, or as an annuity certain whose first instalment falls on the
 * maturity date and whose unpaid balance is credited at the basis's rate.
 */
public final class EducationPricer {

    /** The workbook projects 240 months: the longest term it prices is 20 years. */
    static final int MAX_TERM_YEARS = 20;
    /** The workbook's annuity schedule holds 120 instalments. */
    static final int MAX_INSTALMENTS = 120;

    private EducationPricer() {}

    public static EducationQuote quote(EducationBasis basis, EligibilityBounds bounds, EducationQuoteInput in,
                                       int ageAtEntry) {
        check(basis, bounds, in, ageAtEntry);
        int term = in.termYears();
        int perYear = in.frequency().instalmentsPerYear();
        double i = pct(basis.discountRatePercent());
        double margin = pct(basis.profitMarginPercent());
        double collection = pct(basis.collectionExpensePercent());
        double qDeath = pct(basis.deathProbabilityPercent());
        double qPtd = pct(basis.ptdProbabilityPercent());
        double qCi = pct(basis.ciProbabilityPercent());
        double fraction = pct(basis.immediateBenefitPercent());
        double inflation = in.inflationPercent() == null ? 0 : pct(in.inflationPercent());
        double multiplier = Math.pow(1 + inflation, term);                              // Assumptions!B27
        boolean direct = in.channel() == EducationQuoteInput.Channel.DIRECT;

        double hDeath = -Math.log(1 - qDeath) / 12;                                      // B22
        double hPtd = in.ptd() ? -Math.log(1 - qPtd) / 12 : 0;                            // B23
        double hCi = in.ci() ? -Math.log(1 - qCi) / 12 : 0;                               // B24
        double hazard = hDeath + hPtd + hCi;
        double protectionQ = qDeath + (in.ptd() ? qPtd : 0) + (in.ci() ? qCi : 0);

        int months = 12 * MAX_TERM_YEARS;
        double[] premiumFactor = new double[months + 1];   // K
        double[] firstYearSavings = new double[months + 1]; // I, kept for the commission on premium
        double[] endFactor = new double[months + 1];       // E
        double[] fixedCost = new double[months + 1];       // N
        double[] claimPerSa = new double[months + 1];      // O+P+Q
        double[] capitalPerSa = new double[months + 1];    // R
        double[] extraCommissionPerSa = new double[months + 1]; // S
        double netPremiumFactor = 0;                       // B25 = sum L
        double pvFixed = 0;                                // B28
        double pvDeath = 0, pvPtd = 0, pvCi = 0, pvCapital = 0, pvExtra = 0;  // B30..B34
        double active = 0, previousEvents = 0;
        for (int t = 1; t <= months; t++) {
            int year = (t - 1) / 12 + 1;                                                  // B
            boolean inTerm = t <= 12 * term;
            active = !inTerm ? 0 : (t == 1 ? 1 : active - previousEvents);                // C
            double events = active * (1 - Math.exp(-hazard));                             // D
            double end = Math.pow(1 + i, -t / 12.0);                                      // E
            double start = Math.pow(1 + i, -(t - 1) / 12.0);                              // F
            double due = inTerm && (t - 1) % (12 / perYear) == 0 ? 1 : 0;                 // G
            double savingsComm = direct ? 0 : pct(year == 1
                ? basis.savingsCommissionFirstYearPercent() : basis.savingsCommissionRenewalPercent());    // I
            double protectionComm = direct ? 0 : pct(year == 1
                ? basis.protectionCommissionFirstYearPercent() : basis.protectionCommissionRenewalPercent()); // J
            double k = active * start * due;                                              // K (escalation disabled)
            netPremiumFactor += k * (1 - savingsComm - collection - margin);              // L
            double n = (inTerm ? basis.monthlyAdminExpense().doubleValue()
                * Math.pow(1 + pct(basis.expenseInflationPercent()), (t - 1) / 12.0) * end : 0)
                + (t == 1 ? basis.initialExpense().doubleValue() : 0);                    // N
            pvFixed += n;
            double o = hazard == 0 ? 0 : events * hDeath / hazard * fraction * end;       // O
            double p = hazard == 0 ? 0 : events * hPtd / hazard * fraction * end;         // P
            double q = hazard == 0 ? 0 : events * hCi / hazard * fraction * end;          // Q
            double r = inTerm ? pct(basis.capitalAllowancePercent()) / 12 * end : 0;      // R
            double s = k * (protectionComm - savingsComm) * protectionQ / perYear;        // S
            pvDeath += o; pvPtd += p; pvCi += q; pvCapital += r; pvExtra += s;
            premiumFactor[t] = k; firstYearSavings[t] = savingsComm; endFactor[t] = end; fixedCost[t] = n;
            claimPerSa[t] = o + p + q; capitalPerSa[t] = r; extraCommissionPerSa[t] = s;
            previousEvents = events;
        }

        boolean instalments = in.payout() == EducationQuoteInput.Payout.INSTALMENTS;
        int perYearPaid = instalments ? in.instalmentFrequency().perYear() : 1;
        int count = instalments ? in.instalmentYears() * perYearPaid : 0;                 // B44
        double credit = pct(basis.annuityCreditingRatePercent());
        double annuityDue = 1, pricingSum = 0;                                            // B45, sum Annuity!D
        if (instalments) {
            annuityDue = 0;
            for (int k = 1; k <= count; k++) {
                double yearsAfter = (k - 1) / (double) perYearPaid;
                annuityDue += Math.pow(1 + credit, -yearsAfter);
                pricingSum += Math.pow(1 + i, -yearsAfter);
            }
        }
        double payoutFactor = instalments ? pricingSum / annuityDue : 1;                  // B46
        double pvEducation = multiplier * Math.pow(1 + i, -term) * payoutFactor;          // B29
        double costPerSa = pvEducation + pvDeath + pvPtd + pvCi + pvCapital + pvExtra;    // B35

        boolean budget = in.mode() == EducationQuoteInput.Mode.BUDGET;
        double sumAssured = budget
            ? (in.amount().doubleValue() * netPremiumFactor - pvFixed) / costPerSa
            : in.amount().doubleValue();                                                  // B36
        if (budget && sumAssured <= 0) {
            throw new EducationQuoteRefusedException("A premium of " + in.amount().toPlainString()
                + " does not cover the plan's fixed costs; choose a larger amount");
        }
        if (budget) {
            checkTargetLimits(bounds, BigDecimal.valueOf(sumAssured));                    // the solved target too
        }
        double premium = budget ? in.amount().doubleValue()
            : (pvFixed + sumAssured * costPerSa) / netPremiumFactor;                      // B37

        double pvPremium = 0, profit = 0;
        for (int t = 1; t <= months; t++) {
            double paid = premiumFactor[t] * premium;                                     // T
            pvPremium += paid;
            double claims = claimPerSa[t] * sumAssured;                                   // U
            double lump = (t == 12 * term && !instalments) ? sumAssured * multiplier * endFactor[t] : 0; // V
            double expenses = fixedCost[t] + capitalPerSa[t] * sumAssured + paid * collection;           // W
            double commission = paid * firstYearSavings[t] + extraCommissionPerSa[t] * sumAssured;       // X
            profit += paid - claims - lump - expenses - commission;                       // Y
        }
        double fund = sumAssured * multiplier;
        double instalment = instalments ? fund / annuityDue : 0;                          // E11
        if (instalments) {
            for (int k = 1; k <= count; k++) {                                            // Annuity!I
                profit -= instalment * Math.pow(1 + i, -(k - 1) / (double) perYearPaid) * Math.pow(1 + i, -term);
            }
        }

        BigDecimal premiumMoney = money(premium);
        BigDecimal savings = money(sumAssured * pvEducation / netPremiumFactor);
        BigDecimal death = money(sumAssured * pvDeath / netPremiumFactor);
        BigDecimal ptd = money(sumAssured * pvPtd / netPremiumFactor);
        BigDecimal ci = money(sumAssured * pvCi / netPremiumFactor);
        BigDecimal other = premiumMoney.subtract(savings).subtract(death).subtract(ptd).subtract(ci);
        BigDecimal fundMoney = money(fund);
        BigDecimal instalmentMoney = instalments ? money(instalment) : null;
        BigDecimal totalPaidOut = instalments ? instalmentMoney.multiply(BigDecimal.valueOf(count)) : fundMoney;
        // The agent's commission on one payment (2026-12-18): column X for a payment actually made, without the
        // survival and discount the cash flow weighs it by. Nil on a direct sale, which the premium priced without it.
        BigDecimal commissionFirstYear = direct ? BigDecimal.ZERO.setScale(2) : commissionPerPayment(premiumMoney,
            sumAssured, basis.savingsCommissionFirstYearPercent(), basis.protectionCommissionFirstYearPercent(),
            protectionQ, perYear);
        BigDecimal commissionRenewal = direct ? BigDecimal.ZERO.setScale(2) : commissionPerPayment(premiumMoney,
            sumAssured, basis.savingsCommissionRenewalPercent(), basis.protectionCommissionRenewalPercent(),
            protectionQ, perYear);
        return new EducationQuote(premiumMoney,
            premiumMoney.multiply(BigDecimal.valueOf(perYear)),
            premiumMoney.multiply(BigDecimal.valueOf((long) perYear * term)),
            savings, death, ptd, ci, other,
            money(sumAssured), fundMoney, money(sumAssured * fraction),
            instalmentMoney, count, totalPaidOut, totalPaidOut.subtract(fundMoney),
            money(profit), BigDecimal.valueOf(profit / pvPremium * 100).setScale(4, RoundingMode.HALF_UP),
            commissionFirstYear, commissionRenewal);
    }

    /**
     * The savings rate on the whole premium, plus the protection rate's excess over it on the risk part: target x the
     * chosen events' yearly probability, spread over the year's payments (the workbook's columns I, J and S).
     */
    private static BigDecimal commissionPerPayment(BigDecimal premium, double sumAssured, BigDecimal savingsPercent,
                                                   BigDecimal protectionPercent, double protectionQ, int perYear) {
        double savings = pct(savingsPercent);
        double onPremium = premium.doubleValue() * savings;
        double onRisk = sumAssured * (pct(protectionPercent) - savings) * protectionQ / perYear;
        return money(onPremium + onRisk);
    }

    private static void check(EducationBasis basis, EligibilityBounds bounds, EducationQuoteInput in, int ageAtEntry) {
        if (basis == null || !basis.education()) {
            throw new EducationQuoteRefusedException("This product is not priced by the education formula");
        }
        if (in.mode() == null || in.amount() == null || in.amount().signum() <= 0) {
            throw new EducationQuoteRefusedException("Give the education target, or the amount the customer can pay, above zero");
        }
        int minAge = bounds.minEntryAge() != null ? bounds.minEntryAge() : 0;
        int maxAge = bounds.maxEntryAge() != null ? bounds.maxEntryAge() : 120;
        if (ageAtEntry < minAge || ageAtEntry > maxAge) {
            throw new EducationQuoteRefusedException("This plan takes parents aged " + minAge + " to " + maxAge
                + " at the start; this parent would be " + ageAtEntry);
        }
        int minYears = bounds.minTermMonths() != null ? bounds.minTermMonths() / 12 : 1;
        int maxYears = Math.min(MAX_TERM_YEARS, bounds.maxTermMonths() != null ? bounds.maxTermMonths() / 12 : MAX_TERM_YEARS);
        if (in.termYears() < minYears || in.termYears() > maxYears) {
            throw new EducationQuoteRefusedException("The plan runs " + minYears + " to " + maxYears
                + " years, in whole years; " + in.termYears() + " was asked for");
        }
        if (in.frequency() == null || in.frequency() == PremiumFrequency.SINGLE) {
            throw new EducationQuoteRefusedException("The premium is paid monthly, quarterly or yearly");
        }
        if (in.channel() == null) {
            throw new EducationQuoteRefusedException("Say whether the plan is sold by an agent or directly");
        }
        if (in.ptd() && !basis.offersPtd()) {
            throw new EducationQuoteRefusedException("This product does not offer permanent total disability cover");
        }
        if (in.ci() && !basis.offersCi()) {
            throw new EducationQuoteRefusedException("This product does not offer critical illness cover");
        }
        boolean inflation = in.inflationPercent() != null && in.inflationPercent().signum() != 0;
        if (inflation && !basis.offersInflation()) {
            throw new EducationQuoteRefusedException("This product does not offer inflation protection");
        }
        if (inflation && (in.inflationPercent().signum() < 0 || in.inflationPercent().compareTo(BigDecimal.valueOf(20)) > 0)) {
            throw new EducationQuoteRefusedException("Inflation protection is between 0% and 20% a year");
        }
        if (in.payout() == null) {
            throw new EducationQuoteRefusedException("Say how the education money is paid: at once, or in instalments");
        }
        if (in.payout() == EducationQuoteInput.Payout.INSTALMENTS) {
            if (!basis.offersInstalments()) {
                throw new EducationQuoteRefusedException("This product pays the education money at once only");
            }
            if (in.instalmentYears() == null || in.instalmentYears() < 1 || in.instalmentFrequency() == null) {
                throw new EducationQuoteRefusedException("Say over how many years, and how often, the instalments are paid");
            }
            if (in.instalmentYears() * in.instalmentFrequency().perYear() > MAX_INSTALMENTS) {
                throw new EducationQuoteRefusedException("At most " + MAX_INSTALMENTS + " instalments can be paid");
            }
        }
        if (in.mode() == EducationQuoteInput.Mode.TARGET) {
            checkTargetLimits(bounds, in.amount());
        }
    }

    private static void checkTargetLimits(EligibilityBounds bounds, BigDecimal target) {
        if (bounds.minSumAssured() != null && target.compareTo(bounds.minSumAssured()) < 0) {
            throw new EducationQuoteRefusedException("The smallest education target is " + bounds.minSumAssured().toPlainString());
        }
        if (bounds.maxSumAssured() != null && target.compareTo(bounds.maxSumAssured()) > 0) {
            throw new EducationQuoteRefusedException("The largest education target is " + bounds.maxSumAssured().toPlainString());
        }
    }

    private static double pct(BigDecimal percent) {
        return percent.doubleValue() / 100;
    }

    private static BigDecimal money(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }
}
