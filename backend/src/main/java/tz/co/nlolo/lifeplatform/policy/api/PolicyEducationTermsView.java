package tz.co.nlolo.lifeplatform.policy.api;

import java.math.BigDecimal;

/**
 * An education-formula policy's terms (education formula cover, Step 2; policy V46): the customer's options as
 * accepted, the commission basis priced on, and the formula's figures at issue. {@code formulaPremium} is the formula's
 * premium before any underwriting loading; the policy's own premium is after it. {@code instalmentAmount} is null and
 * {@code instalmentCount} 0 on a lump sum. {@code eventDate} and {@code eventClaimId} are the one claim the plan paid
 * (Step 3, policy V47); null until then.
 *
 * @param mode TARGET or BUDGET
 * @param payout LUMP_SUM or INSTALMENTS
 * @param channel AGENT or DIRECT
 */
public record PolicyEducationTermsView(String policyNumber, String mode, BigDecimal amount, boolean ptd, boolean ci,
                                       BigDecimal inflationPercent, String payout, Integer instalmentYears,
                                       String instalmentFrequency, String channel, BigDecimal originalSumAssured,
                                       BigDecimal maturityFund, BigDecimal immediateBenefit, BigDecimal instalmentAmount,
                                       int instalmentCount, BigDecimal formulaPremium,
                                       java.time.LocalDate eventDate, java.util.UUID eventClaimId,
                                       // The instalment years after maturity (Step 4, policy V48): null before maturity.
                                       Integer payoutsRemaining, java.time.LocalDate payoutsEndedOn,
                                       java.time.LocalDate parentDiedOn,
                                       // The agent's commission on each payment, as priced (policy V49): in the first
                                       // 12 months, and after. Nil on a direct sale; null on a plan issued before V49.
                                       BigDecimal commissionFirstYear, BigDecimal commissionRenewal) {}
