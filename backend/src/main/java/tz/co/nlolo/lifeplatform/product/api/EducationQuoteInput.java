package tz.co.nlolo.lifeplatform.product.api;

import java.math.BigDecimal;

/**
 * One customer's choices on an education-formula plan -- every option is chosen per policy (the user, 2026-12-17).
 *
 * @param amount            TARGET: the education target (original sum insured); BUDGET: the premium per payment
 * @param inflationPercent  null or 0 = no inflation protection
 * @param instalmentYears   INSTALMENTS only: how many years the education money is paid over
 * @param instalmentFrequency INSTALMENTS only
 */
public record EducationQuoteInput(Mode mode, BigDecimal amount, int termYears, PremiumFrequency frequency,
                                  Channel channel, boolean ptd, boolean ci, BigDecimal inflationPercent,
                                  Payout payout, Integer instalmentYears, PayoutFrequency instalmentFrequency) {

    /** TARGET solves the premium for a target; BUDGET solves the target for a premium (the workbook's Pricing mode). */
    public enum Mode { TARGET, BUDGET }

    /** DIRECT pays no commission (the workbook's Distribution channel). */
    public enum Channel { AGENT, DIRECT }

    public enum Payout { LUMP_SUM, INSTALMENTS }
}
