package tz.co.nlolo.lifeplatform.product.api;

import java.math.BigDecimal;

/**
 * An education-formula quote. Money is rounded once, HALF_UP to cents. The five premium parts are a PV cost
 * allocation, not separate accounts (the workbook's note 7); {@code otherCosts} is the balancing part, so the
 * five always add up to the premium exactly.
 *
 * @param originalSumAssured the education target before inflation protection; the immediate benefit is a share of it
 * @param maturityFund       original x (1 + inflation)^term
 * @param instalmentAmount   null on a lump sum
 * @param totalMaturityPayments the lump sum, or instalment x count
 * @param pvProfitMarginPercent PV profit / PV premium, 4 dp
 * @param commissionFirstYear the agent's commission on each payment in the first 12 months; nil on a direct sale
 * @param commissionRenewal   the agent's commission on each later payment; nil on a direct sale
 */
public record EducationQuote(BigDecimal premium, BigDecimal annualPremium, BigDecimal totalContributions,
                             BigDecimal savingsComponent, BigDecimal deathComponent, BigDecimal ptdComponent,
                             BigDecimal ciComponent, BigDecimal otherCosts,
                             BigDecimal originalSumAssured, BigDecimal maturityFund, BigDecimal immediateBenefit,
                             BigDecimal instalmentAmount, int instalmentCount, BigDecimal totalMaturityPayments,
                             BigDecimal additionalInterest, BigDecimal pvProfit, BigDecimal pvProfitMarginPercent,
                             BigDecimal commissionFirstYear, BigDecimal commissionRenewal) {}
