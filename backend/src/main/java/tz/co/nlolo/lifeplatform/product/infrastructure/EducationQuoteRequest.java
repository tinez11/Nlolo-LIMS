package tz.co.nlolo.lifeplatform.product.infrastructure;

import jakarta.validation.constraints.NotNull;
import tz.co.nlolo.lifeplatform.product.api.EducationQuoteInput;
import tz.co.nlolo.lifeplatform.product.api.PayoutFrequency;
import tz.co.nlolo.lifeplatform.product.api.PremiumFrequency;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Period;

/**
 * One customer's choices to price on an education-formula version. The parent's age is taken on {@code asOf}, which
 * defaults to today's civil date, as the funeral quote's is. Every other check is the pricer's, so a refusal reads
 * the same here as on every later screen.
 */
public record EducationQuoteRequest(
    @NotNull LocalDate dateOfBirth, LocalDate asOf,
    @NotNull EducationQuoteInput.Mode mode, @NotNull BigDecimal amount, int termYears,
    @NotNull PremiumFrequency frequency, @NotNull EducationQuoteInput.Channel channel,
    boolean ptd, boolean ci, BigDecimal inflationPercent,
    @NotNull EducationQuoteInput.Payout payout, Integer instalmentYears, PayoutFrequency instalmentFrequency) {

    EducationQuoteInput toInput() {
        return new EducationQuoteInput(mode, amount, termYears, frequency, channel, ptd, ci, inflationPercent, payout,
            instalmentYears, instalmentFrequency);
    }

    int ageAtEntry(LocalDate today) {
        return Period.between(dateOfBirth, asOf != null ? asOf : today).getYears();
    }
}
