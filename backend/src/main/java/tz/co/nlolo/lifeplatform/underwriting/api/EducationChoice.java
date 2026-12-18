package tz.co.nlolo.lifeplatform.underwriting.api;

import java.math.BigDecimal;
import java.math.RoundingMode;
import tz.co.nlolo.lifeplatform.product.api.EducationQuoteInput;
import tz.co.nlolo.lifeplatform.product.api.PayoutFrequency;

/**
 * What an education-formula case is being sold (education formula cover, Step 2, 2026-12-17): the customer's own
 * options, every one chosen per policy (the user, 2026-12-17). The term, the premium frequency and whether an agent
 * earns commission are the case's own, so they are not repeated here; the version's offers and limits are checked by
 * the pricer, {@code ProductApi.quoteEducation}, the only computation.
 *
 * @param mode       TARGET: {@code amount} is the education target; BUDGET: it is the premium the customer can pay
 * @param inflationPercent a year, 0 or null for none
 * @param instalmentYears  and {@code instalmentFrequency}: INSTALMENTS only
 */
public record EducationChoice(EducationQuoteInput.Mode mode, BigDecimal amount, boolean ptd, boolean ci,
                              BigDecimal inflationPercent, EducationQuoteInput.Payout payout,
                              Integer instalmentYears, PayoutFrequency instalmentFrequency) {

    /**
     * The stored shape: a lump sum carries no instalment terms, no inflation is 0, and money and percents at the
     * columns' scales -- so what was recorded equals what is read back.
     */
    public EducationChoice normalised() {
        boolean instalments = payout == EducationQuoteInput.Payout.INSTALMENTS;
        return new EducationChoice(mode, amount == null ? null : amount.setScale(2, RoundingMode.HALF_UP), ptd, ci,
            (inflationPercent == null ? BigDecimal.ZERO : inflationPercent).setScale(4, RoundingMode.HALF_UP),
            payout, instalments ? instalmentYears : null, instalments ? instalmentFrequency : null);
    }
}
