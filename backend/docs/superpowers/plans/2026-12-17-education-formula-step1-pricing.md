# Education Formula Cover — Step 1: Pricing Engine + Assumptions — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task (the user's standing preference is direct implementation, not subagents). Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A product version in category EDUCATION_SAVINGS can carry the BUMACO education formula as its pricing (assumptions stored on the version), and `ProductApi.quoteEducation` prices any combination of the customer's options exactly as the spreadsheet does.

**Architecture:** A pure, static `EducationPricer` (product/domain) replicates the workbook's Assumptions, Cash Flow (240 months) and Annuity Schedule (120 instalments) tabs. The assumptions are an `EducationBasis` record stored one row per version in `product.education_terms` (V36), written and read by an `EducationTermsStore`, as `UnitLinkedTermsStore` does. The table is read only after the category gate, so no other test class needs V36. Publishing gains one overload; the controller gains `education` on the publish body, plus a quote endpoint. The console's publish form gains an "Education formula" product type with its assumption fields (impeccable skill, DESIGN.md).

**Tech Stack:** Java 21, Spring Boot, JPA, Postgres 16 (Testcontainers in tests), JUnit 5 + AssertJ; React + TypeScript + zod + react-hook-form, Vitest.

**Design doc:** `backend/docs/superpowers/specs/2026-12-17-education-formula-cover-design.md`. **Source model:** `.scratch/education-annuity/reference/BUMACO_Education_Fixed_Premium - Copy.xlsx`.

## Global Constraints

- The figures are **test data only**. The seeded product name says "(test figures)"; the actuary confirms them before sale.
- The pricer must reproduce the sheet sample **to the cent**: premium 1,496,276.53; instalment 27,591,412.77; PV profit margin 5.00%.
- Money is rounded **once, at the end**, HALF_UP to 2 dp. Internal arithmetic uses `double`, as Excel does.
- Premium frequencies are MONTHLY, QUARTERLY and ANNUALLY only. The platform has no semi-annual billing; the sheet's "Semi-annual" premium is not offered. Instalment frequency (a payout) may be ANNUAL, SEMI_ANNUAL, QUARTERLY or MONTHLY (`PayoutFrequency`).
- Percentages are written as percents everywhere in the API and UI (9 means 9%), like `FrequencyLoading`. Only the pricer divides by 100.
- Age bounds and term bounds come from the version's existing `EligibilityBounds` (entry age 20–55, term 60–240 months for the sample). They are not duplicated in the basis.
- Commit explicit paths only (`git commit -- <paths>`), never `git add -A`.
- Maven runs on the host: `cd backend && JAVA_HOME=~/.jdks/jdk-21.0.12.1+1 ./mvnw -o -q test -Dtest=<Class>`. Run one heavy job at a time. Stop the dev backend before any `clean`.
- Vitest runs from PowerShell, in `C:\Users\USER\Desktop\digital-life-insurance-platform\frontend` (uppercase `C:`): `npx vitest run <file>`.
- Never run Prettier.
- All frontend work goes through the impeccable skill and follows `DESIGN.md` and `.impeccable/design.json`: existing `Section` and `FormField` components, navy/teal tokens, plain-language labels, no new fonts or colours.
- Branch: `education-formula-step1` off `main`.

---

## File Structure

| File | Responsibility |
|---|---|
| `backend/src/main/java/tz/co/nlolo/lifeplatform/product/api/EducationBasis.java` (create) | The version's assumptions; `none()` for every other version |
| `.../product/api/EducationQuoteInput.java` (create) | One customer's choices (mode, amount, term, frequency, channel, PTD, CI, inflation, payout option) |
| `.../product/api/EducationQuote.java` (create) | The priced result, money at 2 dp |
| `.../product/api/EducationQuoteRefusedException.java` (create) | A quote the version cannot price, in words a person can act on |
| `.../product/api/NotAnEducationFormulaProductException.java` (create) | 404 for a quote on any other version |
| `.../underwriting/application/UnderwritingApiImpl.java`, `ProposalAmendments.java` (modify) | Sales guard: no case on a formula version until Step 2 |
| `.../product/domain/EducationPricer.java` (create) | The one computation: the workbook, month by month |
| `.../product/domain/EducationBasisValidator.java` (create) | Publish rules for a formula version |
| `.../product/domain/EducationTermsEntity.java` (create) | JPA row of `product.education_terms` |
| `.../product/infrastructure/EducationTermsRepository.java` (create) | Spring Data repository |
| `.../product/application/EducationTermsStore.java` (create) | Persist and read, kept out of ProductApiImpl's constructor |
| `backend/db-migrations/product/V36__education_terms.sql` (create) | Table, CHECKs, RLS, grant |
| `.../product/api/ProductApi.java` (modify) | Publish overload, `resolveEducationBasis`, `quoteEducation` |
| `.../product/application/ProductApiImpl.java` (modify) | Wire validator, store, quote |
| `.../product/infrastructure/EducationRequest.java`, `EducationQuoteRequest.java` (create) | HTTP bodies |
| `.../product/infrastructure/PublishVersionRequest.java`, `ProductController.java`, `ProductExceptionHandler.java` (modify) | `education` on publish, quote + terms endpoints, 422 mapping |
| `backend/api/openapi/openapi-product.yaml` (modify) | Contract for both new shapes and endpoints |
| `backend/src/test/java/tz/co/nlolo/lifeplatform/product/EducationPricerTest.java` (create) | Golden cases + refusals |
| `.../product/EducationBasisValidatorTest.java` (create) | Publish rules |
| `.../product/ProductApiIntegrationTest.java` (modify) | Publish → resolve → quote round trip on Postgres |
| `frontend/src/features/products/educationSchema.ts` (+ `.test.ts`) (create) | Form fields, defaults (the sheet's), validation, request mapping |
| `frontend/src/features/products/EducationTermsSection.tsx` (create) | The assumption fields |
| `frontend/src/features/products/productKind.ts`, `PublishVersionForm.tsx`, `publishVersionSchema.ts` (modify) | New kind `EDUCATION_FORMULA` and wiring |
| `backend/scripts/bumaco-education-demo.sh` (create) | Publishes "Elimu Cover (test figures)" through the real API and checks the golden quote |

---

### Task 1: The pricer, proven against the sheet

**Files:**
- Create: `backend/src/main/java/tz/co/nlolo/lifeplatform/product/api/EducationBasis.java`
- Create: `backend/src/main/java/tz/co/nlolo/lifeplatform/product/api/EducationQuoteInput.java`
- Create: `backend/src/main/java/tz/co/nlolo/lifeplatform/product/api/EducationQuote.java`
- Create: `backend/src/main/java/tz/co/nlolo/lifeplatform/product/api/EducationQuoteRefusedException.java`
- Create: `backend/src/main/java/tz/co/nlolo/lifeplatform/product/domain/EducationPricer.java`
- Test: `backend/src/test/java/tz/co/nlolo/lifeplatform/product/EducationPricerTest.java`

**Interfaces:**
- Consumes: `product.api.EligibilityBounds`, `PremiumFrequency`, `PayoutFrequency` (existing).
- Produces:
  - `EducationBasis` (record, below) with `static EducationBasis none()`, `boolean education()` and `static EducationBasis bumacoSample()`.
  - `EducationQuoteInput(Mode mode, BigDecimal amount, int termYears, PremiumFrequency frequency, Channel channel, boolean ptd, boolean ci, BigDecimal inflationPercent, Payout payout, Integer instalmentYears, PayoutFrequency instalmentFrequency)`, with nested enums `Mode {TARGET, BUDGET}`, `Channel {AGENT, DIRECT}`, `Payout {LUMP_SUM, INSTALMENTS}`.
  - `EducationQuote` (record, below).
  - `EducationPricer.quote(EducationBasis basis, EligibilityBounds bounds, EducationQuoteInput in, int ageAtEntry) : EducationQuote`.

- [ ] **Step 1: Write the records the test needs**

`EducationBasis.java`:
```java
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
```

`EducationQuoteInput.java`:
```java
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
```

`EducationQuote.java`:
```java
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
 */
public record EducationQuote(BigDecimal premium, BigDecimal annualPremium, BigDecimal totalContributions,
                             BigDecimal savingsComponent, BigDecimal deathComponent, BigDecimal ptdComponent,
                             BigDecimal ciComponent, BigDecimal otherCosts,
                             BigDecimal originalSumAssured, BigDecimal maturityFund, BigDecimal immediateBenefit,
                             BigDecimal instalmentAmount, int instalmentCount, BigDecimal totalMaturityPayments,
                             BigDecimal additionalInterest, BigDecimal pvProfit, BigDecimal pvProfitMarginPercent) {}
```

`EducationQuoteRefusedException.java`:
```java
package tz.co.nlolo.lifeplatform.product.api;

/** An education quote the version cannot price, in words a person can act on. 422. */
public class EducationQuoteRefusedException extends RuntimeException {
    public EducationQuoteRefusedException(String message) { super(message); }
}
```

- [ ] **Step 2: Write the failing golden test**

The first case is the workbook's own defaults. Cases 2 and 3 come from the same formulas re-evaluated (checked 2026-12-17); the user will confirm them against Excel before the step merges.

```java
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
```

- [ ] **Step 3: Run it and watch it fail**

Run: `cd backend && JAVA_HOME=~/.jdks/jdk-21.0.12.1+1 ./mvnw -o -q test -Dtest=EducationPricerTest`
Expected: compilation FAILS, because `EducationPricer` does not exist.

- [ ] **Step 4: Write the pricer**

`EducationPricer.java`. Column letters in the comments are the workbook's, so a reviewer can check each line against the sheet.
```java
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
        return new EducationQuote(premiumMoney,
            premiumMoney.multiply(BigDecimal.valueOf(perYear)),
            premiumMoney.multiply(BigDecimal.valueOf((long) perYear * term)),
            savings, death, ptd, ci, other,
            money(sumAssured), fundMoney, money(sumAssured * fraction),
            instalmentMoney, count, totalPaidOut, totalPaidOut.subtract(fundMoney),
            money(profit), BigDecimal.valueOf(profit / pvPremium * 100).setScale(4, RoundingMode.HALF_UP));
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
```

The test message for the age refusal checks for "20 to 55" and the term refusal for "5 to 20 years". Both match the strings above.

- [ ] **Step 5: Run the test and see it pass**

Run: `cd backend && JAVA_HOME=~/.jdks/jdk-21.0.12.1+1 ./mvnw -o -q test -Dtest=EducationPricerTest`
Expected: PASS, 7 tests. If a golden figure misses by a cent, compare the failing column against the workbook before changing any rounding. The node replica of 2026-12-17 matched every column.

- [ ] **Step 6: Commit**

```bash
git commit -m "feat(product): the education formula pricer, reproducing the BUMACO workbook to the cent" -- \
  backend/src/main/java/tz/co/nlolo/lifeplatform/product/api/EducationBasis.java \
  backend/src/main/java/tz/co/nlolo/lifeplatform/product/api/EducationQuoteInput.java \
  backend/src/main/java/tz/co/nlolo/lifeplatform/product/api/EducationQuote.java \
  backend/src/main/java/tz/co/nlolo/lifeplatform/product/api/EducationQuoteRefusedException.java \
  backend/src/main/java/tz/co/nlolo/lifeplatform/product/domain/EducationPricer.java \
  backend/src/test/java/tz/co/nlolo/lifeplatform/product/EducationPricerTest.java
```
(`git add` the new files first, by path.)

---

### Task 2: Publish rules for a formula version

**Files:**
- Create: `backend/src/main/java/tz/co/nlolo/lifeplatform/product/domain/EducationBasisValidator.java`
- Test: `backend/src/test/java/tz/co/nlolo/lifeplatform/product/EducationBasisValidatorTest.java`

**Interfaces:**
- Consumes: `EducationBasis` (Task 1), `ProductCategory`, `ProductApi.BaseRateInput`, `ProductApi.RatingFactorInput`, `ProductApi.BenefitInput`, `PayoutPlan`, `EligibilityBounds`, `InvalidProductVersionException` (existing).
- Produces: `EducationBasisValidator.validate(ProductCategory category, EducationBasis basis, List<BaseRateInput> baseRates, List<RatingFactorInput> ratingTable, FrequencyLoading frequencyLoading, CashValuePlan cashValue, AccumulationPlan accumulationPlan, DepositPlan depositPlan, BonusPlan bonusPlan, List<BenefitInput> benefits, PayoutPlan payoutPlan, EligibilityBounds bounds)`. It throws `InvalidProductVersionException`.

Rules (each one tested):
1. A basis on any category but EDUCATION_SAVINGS → "Only an education product can be priced by the education formula".
2. On a formula version, anything the formula never reads is refused, each with its own sentence (its price or value would be read by nothing, as with funeral):
   - base rates or rating factors → "An education-formula version is priced by its assumptions; it carries no rate table or rating factors";
   - a frequency loading (`!frequencyLoading.equals(FrequencyLoading.none())`) → "… carries no instalment loadings; the formula prices each frequency itself";
   - a cash-value table (`cashValue.isPresent()`) → "… has no surrender values: the actuary's model has none";
   - an account or term account (`accumulationPlan.isAccount()`), a deposit (`depositPlan.isDeposit()`), with-profits (`bonusPlan.participating()`) → one sentence each;
   - `payoutPlan.terms().deathBenefitPremiumPercent() != null` → "… pays the immediate benefit on death, not a return of premiums".
3. Every rate present and in range: discount > 0 and ≤ 50; margin 0 to < 50; each expense ≥ 0; each commission and collection 0 to 100; death probability > 0 and < 100; PTD and CI probability ≥ 0 and < 100 (and > 0 when offered); immediate benefit > 0 and ≤ 100; crediting 0 to 50. Each message names the field in plain words, e.g. "The discount rate must be above 0% and at most 50%".
4. The benefit schedule must carry DEATH as PERCENTAGE_OF_SUM_ASSURED at exactly the immediate-benefit percent. PTD (DISABILITY) and CI rows must be present when offered, at the same percent, and absent when not → "The death benefit must be 75% of the sum insured, the same as the immediate benefit". Any other benefit type (MATURITY, SURRENDER, ACCIDENTAL_DEATH, …) is refused: the maturity is paid by the payout plan, and the formula prices nothing else → "An education-formula version's benefits are death, and disability or critical illness when offered".
5. The payout plan must carry exactly one MATURITY row at PERCENT_OF_SA 100 and nothing else → "An education-formula version pays its fund at maturity: one maturity row at 100%".
6. Bounds must give entry ages and a term in whole years: minTermMonths and maxTermMonths present, multiples of 12, ≤ 240 → "The term must be set in whole years, up to 20".

- [ ] **Step 1: Write the failing test.** Use `EducationBasis.bumacoSample()` plus one valid version shape:
  - benefits: DEATH, DISABILITY and CRITICAL_ILLNESS, each `PERCENTAGE_OF_SUM_ASSURED` 75;
  - payout `PayoutPlan.authored(new PayoutTerms(15, …), List.of(maturity 100))`, copied from `PayoutPlanValidatorTest`'s maturity fixture;
  - bounds `new EligibilityBounds(20, 55, 60, 240, null, null)`.

  Assert that the valid shape passes (`assertThatCode(...).doesNotThrowAnyException()`). Then break one rule per test and assert the exact message. Include `validate(ProductCategory.TERM_LIFE, EducationBasis.none(), ...)` passing silently: `none()` is never checked.
- [ ] **Step 2: Run it and watch it fail** (`-Dtest=EducationBasisValidatorTest`): compilation fails.
- [ ] **Step 3: Implement.** Pure and static. Return at once when `!basis.education()`, except for rule 1, which only applies when a basis is present. Follow `FuneralPlanValidator`'s shape and helper names.
- [ ] **Step 4: Run it and see it pass.**
- [ ] **Step 5: Commit** with an explicit-path commit: `feat(product): publish rules for an education-formula version`.

---

### Task 3: Store it on the version (V36) and publish through the API

**Files:**
- Create: `backend/db-migrations/product/V36__education_terms.sql`
- Create: `.../product/domain/EducationTermsEntity.java`, `.../product/infrastructure/EducationTermsRepository.java`, `.../product/application/EducationTermsStore.java`
- Modify: `.../product/api/ProductApi.java`, `.../product/application/ProductApiImpl.java` (publish chain ~lines 338–420; resolve beside `resolveUnitLinkedPlan` ~line 1234)
- Test: `backend/src/test/java/tz/co/nlolo/lifeplatform/product/ProductApiIntegrationTest.java` (add V36 to `applyMigrations`, plus 3 tests)

**Interfaces:**
- Consumes: `EducationBasis`, `EducationBasisValidator` (Tasks 1–2).
- Produces:
  - `ProductApi.publishVersion(..., UnitLinkedPlan unitLinkedPlan, Ifrs17Terms ifrs17, EducationBasis education, String publishedBy)`: a new final overload. The existing `(… Ifrs17Terms ifrs17, String publishedBy)` delegates with `EducationBasis.none()`.
  - `ProductApi.resolveEducationBasis(UUID productVersionId) : EducationBasis` (`none()` when absent or not EDUCATION_SAVINGS).

- [ ] **Step 1: Write the migration**

```sql
-- db-migrations/product/V36__education_terms.sql
-- BUMACO education cover (2026-12-17): an education-formula version's assumptions -- the workbook's Assumptions tab --
-- one row per version, every rate a percent. Absent on every other version, and read only once the category says
-- EDUCATION_SAVINGS, so no test class that never publishes one needs this file.
CREATE TABLE product.education_terms (
    product_version_id                     UUID PRIMARY KEY REFERENCES product.product_version(product_version_id),
    tenant_id                              UUID NOT NULL,
    discount_rate_percent                  NUMERIC(9,6) NOT NULL CHECK (discount_rate_percent > 0 AND discount_rate_percent <= 50),
    profit_margin_percent                  NUMERIC(9,6) NOT NULL CHECK (profit_margin_percent >= 0 AND profit_margin_percent < 50),
    initial_expense                        NUMERIC(19,2) NOT NULL CHECK (initial_expense >= 0),
    monthly_admin_expense                  NUMERIC(19,2) NOT NULL CHECK (monthly_admin_expense >= 0),
    expense_inflation_percent              NUMERIC(9,6) NOT NULL CHECK (expense_inflation_percent BETWEEN 0 AND 100),
    collection_expense_percent             NUMERIC(9,6) NOT NULL CHECK (collection_expense_percent BETWEEN 0 AND 100),
    death_probability_percent              NUMERIC(9,6) NOT NULL CHECK (death_probability_percent > 0 AND death_probability_percent < 100),
    ptd_probability_percent                NUMERIC(9,6) NOT NULL CHECK (ptd_probability_percent >= 0 AND ptd_probability_percent < 100),
    ci_probability_percent                 NUMERIC(9,6) NOT NULL CHECK (ci_probability_percent >= 0 AND ci_probability_percent < 100),
    immediate_benefit_percent              NUMERIC(9,6) NOT NULL CHECK (immediate_benefit_percent > 0 AND immediate_benefit_percent <= 100),
    savings_commission_first_year_percent  NUMERIC(9,6) NOT NULL CHECK (savings_commission_first_year_percent BETWEEN 0 AND 100),
    savings_commission_renewal_percent     NUMERIC(9,6) NOT NULL CHECK (savings_commission_renewal_percent BETWEEN 0 AND 100),
    protection_commission_first_year_percent NUMERIC(9,6) NOT NULL CHECK (protection_commission_first_year_percent BETWEEN 0 AND 100),
    protection_commission_renewal_percent  NUMERIC(9,6) NOT NULL CHECK (protection_commission_renewal_percent BETWEEN 0 AND 100),
    capital_allowance_percent              NUMERIC(9,6) NOT NULL CHECK (capital_allowance_percent BETWEEN 0 AND 100),
    annuity_crediting_rate_percent         NUMERIC(9,6) NOT NULL CHECK (annuity_crediting_rate_percent BETWEEN 0 AND 50),
    offers_ptd                             BOOLEAN NOT NULL,
    offers_ci                              BOOLEAN NOT NULL,
    offers_inflation                       BOOLEAN NOT NULL,
    offers_instalments                     BOOLEAN NOT NULL
);

ALTER TABLE product.education_terms ENABLE ROW LEVEL SECURITY;
CREATE POLICY education_terms_tenant_isolation ON product.education_terms
    USING (tenant_id = NULLIF(current_setting('app.current_tenant_id', true), '')::uuid);

GRANT SELECT, INSERT ON product.education_terms TO app_role;
```

- [ ] **Step 2: Write the failing integration tests** in `ProductApiIntegrationTest` (add `"db-migrations/product/V36__education_terms.sql"` after V35 in `applyMigrations`):
  1. `anEducationFormulaVersionIsPublishedAndReadBack`:
     - create `EDU-F-01` as `ProductCategory.EDUCATION_SAVINGS`;
     - publish with empty rating table and base rates, the Task 2 valid benefits/payout/bounds and `EducationBasis.bumacoSample()`;
     - `resolveEducationBasis(versionId)` equals the sample field by field (`isEqualByComparingTo` on each BigDecimal).
     (The quote round trip is Task 4's test, where `quoteEducation` is added.)
  2. `resolveEducationBasisOnAnOrdinaryVersionIsNone`: a term version via the existing `publishTerm` helper → `education()` is false.
  3. `aFormulaVersionWithARateTableIsRefused`: the education basis plus one base rate → `InvalidProductVersionException` with the rule 2 message.
- [ ] **Step 3: Run them and watch them fail** (`-Dtest=ProductApiIntegrationTest`; Docker Desktop must be running). Compilation fails on the missing overload.
- [ ] **Step 4: Implement**
  - **Entity:** `EducationTermsEntity`, a copy of `UnitLinkedTermsEntity`'s shape: an `@Id product_version_id`, one column per field, a constructor `(UUID tenantId, UUID productVersionId, EducationBasis basis)` and `EducationBasis toBasis()`.
  - **Repository:** `EducationTermsRepository extends JpaRepository<EducationTermsEntity, UUID>`.
  - **Store:** `EducationTermsStore` (package-private `@Component`, like `UnitLinkedTermsStore`):
    - `void persist(UUID tenantId, UUID versionId, EducationBasis basis)` returns at once when `!basis.education()`;
    - `EducationBasis read(UUID versionId)` returns `findById(...).map(EducationTermsEntity::toBasis).orElse(EducationBasis.none())`.
  - **Interface:** every new `ProductApi` method and the new overload are abstract, never `default` (a `default` method skips the `@Transactional` proxy). "Newest overload" below means the one the others delegate to, not a `final` method.
  - **Publish:** in the newest `publishVersion` overload, run `EducationBasisValidator.validate(ProductCategory.valueOf(product.getCategory()), education, baseRates, ratingTable, frequencyLoading, cashValue, accumulationPlan, depositPlan, bonusPlan, benefitSchedule, payoutPlan, bounds)` beside `FuneralPlanValidator.validate`. The `category` local is only declared later (~line 474), so read the category inline as shown. Then exempt a formula version from the rating rule by extending the condition at ~line 465: `} else if (!funeralCategory && !unitLinkedCategory && !creditLifeCategory && !education.education() && ...`. After the version row is saved, call `educationTermsStore.persist(tenantId, versionId, education)` where the unit-linked store is called.
  - **Resolve:** `resolveEducationBasis` is gated by category exactly like `resolveUnitLinkedPlan`.
  - Inject the store through the constructor (one more argument). Update the constructor call in any test that builds `ProductApiImpl` by hand: `grep -rn "new ProductApiImpl(" backend/src/test`.
- [ ] **Step 5: Run them and see them pass.** Also re-run `-Dtest=ProductApiIntegrationTest,ProductContractTest,FuneralPlanValidatorTest` to show nothing else moved.
- [ ] **Step 6: Commit** (explicit paths): `feat(product): an education-formula version keeps its assumptions (product V36)`.

---

### Task 4: `quoteEducation`, the HTTP surface and the contract

**Files:**
- Modify: `.../product/api/ProductApi.java`, `.../product/application/ProductApiImpl.java`
- Create: `.../product/infrastructure/EducationRequest.java`, `.../product/infrastructure/EducationQuoteRequest.java`
- Create: `.../product/api/NotAnEducationFormulaProductException.java` (copy `NotAFuneralProductException`)
- Modify: `.../product/infrastructure/PublishVersionRequest.java`, `ProductController.java`, `ProductExceptionHandler.java`
- Modify: `backend/api/openapi/openapi-product.yaml`
- Modify: `.../underwriting/application/UnderwritingApiImpl.java` (the sales guard, below)
- Test: `ProductApiIntegrationTest`, `backend/src/test/java/tz/co/nlolo/lifeplatform/product/ProductContractTest.java`, one underwriting test for the guard

**Interfaces:**
- Produces:
  - `ProductApi.quoteEducation(UUID productVersionId, EducationQuoteInput input, int ageAtEntry) : EducationQuote`, abstract on the interface. In the impl it carries `@Transactional(readOnly = true, noRollbackFor = EducationQuoteRefusedException.class)`, copied from `quoteFuneral` (`ProductApiImpl:1247-1252`): a refusal is an answer and must not mark the caller's transaction rollback-only, since Step 2's case and issuance code call it inside one. It reads `resolveEducationBasis` and the version's `EligibilityBounds`, then calls `EducationPricer.quote`. This is the only computation for every caller, steps 2–5 included. (The design doc's `quoteEducation(versionId, input)` gains `ageAtEntry` because the pricer refuses ages outside the bounds.)
  - `POST /products/{productId}/versions/{versionId}/education-quote`, body `EducationQuoteRequest` (the input fields plus `dateOfBirth` and an optional `asOf`, as the funeral request has; age on `asOf`, or today in Africa/Dar_es_Salaam). Returns `EducationQuote`. 404 with errorCode `NOT_AN_EDUCATION_FORMULA_PRODUCT` when the basis is `none()`; 422 with errorCode `EDUCATION_QUOTE_REFUSED` and the refusal sentence as `detail`. Access: `hasRole('REALM_AGENTS') or @access.can('products.view')`, the same as the funeral quote.
  - `GET /products/{productId}/versions/{versionId}/education` returns `EducationBasis`, matching its siblings `/unit-linked` and `/funeral`.
  - `PublishVersionRequest.education` (nullable `EducationRequest`, `toBasis()`), passed as the new last plan argument.
  - **Sales guard until Step 2:** `UnderwritingApiImpl.refuseAnEducationFormulaCase(UUID productVersionId)`, called where `refuseAnUnissuableDeposit` is (`UnderwritingApiImpl:267` and `ProposalAmendments:165`). It throws `UnderwritingValidationException("This education product is priced by its formula and can be proposed once the education calculator is ready")` when `productApi.resolveEducationBasis(versionId).education()`. Without it, issuance (`UnderwritingDecisionEventListener.baseRatePerMilleFor`, `:211-214`) would price the seeded product at the flat reference rate and cover every rider whatever the customer chose. Step 2 removes the guard when issuance prices by `quoteEducation`. The read is category-gated and no existing test opens a case on an EDUCATION_SAVINGS product (checked: only `PayoutPlanValidatorTest` and `BordereauCalculatorTest` name the category), so no test's migration list needs V36.
- [ ] **Step 1: Failing tests.**
  - `ProductApiIntegrationTest.theFormulaVersionQuotesTheWorkbookSample`: publish as in Task 3, then `quoteEducation(versionId, sampleInput, 30).premium()` is `1496276.53` and `instalmentAmount()` is `27591412.77`; age 19 throws `EducationQuoteRefusedException`.
  - `ProductContractTest`, following the funeral-quote pattern (`ProductContractTest:1388-1433`): publish through MockMvc, POST `education-quote`, assert `OpenApiValidationMatchers.openApi().isValid(SPEC_PATH)` and `$.premium` = 1496276.53; a refused age asserts 422 and `$.errorCode` = `EDUCATION_QUOTE_REFUSED`; a term version asserts 404 `NOT_AN_EDUCATION_FORMULA_PRODUCT`; GET `/education` is valid against the spec. Add `"db-migrations/product/V36__education_terms.sql"` to `ProductContractTest.applyMigrations` (`:58-98`).
  - The guard: in the underwriting integration test closest to `refuseAnUnissuableDeposit`'s own test (`grep -rn "fixed-term deposit is paid once" backend/src/test`), opening a case on a formula version throws `UnderwritingValidationException` with the sentence above. That test class adds V36 to its migration list.
- [ ] **Step 2: Run them and watch them fail.**
- [ ] **Step 3: Implement.**
  - `ProductExceptionHandler` maps `EducationQuoteRefusedException` to 422 ProblemDetail, the same as `handleFuneralQuoteRefused`, and `NotAnEducationFormulaProductException` to 404, each with the errorCode above.
  - In the YAML, add the schemas `EducationBasis`, `EducationQuoteRequest` and `EducationQuote`, both paths, **and `education` (nullable `EducationBasis`) on `ProductVersionSpec` (`openapi-product.yaml:898`)**, or the frontend's generated type lacks it and Task 5's `tsc` fails. Mark optional fields as nullable rather than giving them defaults: openapi-typescript makes a field with `default:` required.
  - Then regenerate the frontend types: `cd frontend && npm run generate:api`, and check that `frontend/src/types/api/product.ts` changed.
- [ ] **Step 4: Run** `-Dtest=ProductContractTest,ProductApiIntegrationTest,<the guard's test class>` and `npx tsc --noEmit` in frontend. All pass.
- [ ] **Step 5: Commit** (explicit paths, including `frontend/src/types/api/product.ts`): `feat(product): quote an education-formula plan over HTTP; not proposable until Step 2`.

---

### Task 5: The console — "Education formula" product type (impeccable)

**REQUIRED:** invoke the **impeccable** skill before writing UI code, read `DESIGN.md`, and copy the structure of `FuneralTermsSection.tsx` / `funeralSchema.ts`.

**Files:**
- Create: `frontend/src/features/products/educationSchema.ts`, `educationSchema.test.ts`, `EducationTermsSection.tsx`
- Modify: `frontend/src/features/products/productKind.ts`, `publishVersionSchema.ts`, `PublishVersionForm.tsx`, `PublishVersionForm.test.tsx`

**Interfaces:**
- Consumes: the `EducationBasis` schema type from `@/types/api/product` (Task 4).
- Produces:
  - `ProductKind` gains `'EDUCATION_FORMULA'` (label "Education formula", summary "Premium worked out from the actuary's assumptions; riders and instalments chosen per customer.").
  - **How the form tells it apart (review finding, checked 2026-12-17):** `valueBasis` is a form-only field (not in `PublishVersionRequest` nor the YAML), and the kind chooser's radio value is `valueBasis` (`PublishVersionForm.tsx:481-489`); `kindOf` maps `SCALE` to `CASH_VALUE` (`productKind.ts:74-88`). So the new kind gets its **own form-only basis value `'EDUCATION_FORMULA'`**: add it to the `ValueBasis` type, give the `SAVINGS_KINDS` entry `basis: 'EDUCATION_FORMULA'`, and let `kindOf` map it. Replace the fixed array's use in the chooser with `savingsKindsFor(category)`, which includes the new entry only for EDUCATION_SAVINGS (Cash-value plan stays offered there too).
  - Everything that today decides by category must decide by kind for this one:
    - the clearing effect at `PublishVersionForm.tsx:291-297` sets `ratingTable` to `[]` (not `neutralRatingRows()`) when `kind === 'EDUCATION_FORMULA'`, and the defaults at `:206` follow;
    - the client rating rule at `publishVersionSchema.ts:1270` skips the AGE + SUM_ASSURED_BAND requirement for this kind;
    - the cash-value and with-profits sections are hidden for this kind (`CASH_VALUE_CATEGORIES`, `:330`, still lists EDUCATION_SAVINGS for Cash-value plan);
    - `toApiRequest` (`publishVersionSchema.ts:1399-1406`) sends `education: toEducationRequest(values)` and no `cashValue`, `bonus`, `accumulation`, `deposit` or loadings for this kind, and sends `education: null` for every other kind.
  - `educationFieldsShape`, `blankEducationFields()` (prefilled with the sheet's figures), `validateEducation(kind, values, ctx)` and `toEducationRequest(values): EducationBasis`.

Behaviour:
- Pricing step for this kind: no base-rate grid, no rating adjustments, no instalment loadings. It shows `EducationTermsSection` in three `Section`s:
  - "Money and expenses": discount rate %, profit margin %, set-up cost, monthly admin cost, cost growth %, collection cost %.
  - "Risk and benefits": death %, then PTD % and CI % (each beside an "Offer" checkbox), immediate benefit % (default 75), capital allowance %.
  - "Commission and payout": the four commission % fields, an "Offer inflation protection" checkbox, an "Offer instalments" checkbox, instalment interest %.
  - Each field has a one-line hint in plain words, for example "Death % — the chance a parent dies in a year, e.g. 0.89".
- "What it pays" for this kind is shown, not chosen: DEATH, and PTD/CI when offered, at the immediate-benefit %, plus the maturity row at 100%. The form builds these rows itself, as credit life shows its benefits. "Who can buy" asks entry ages and the term in years (×12 to months).
- Steps 1–6 of TDD: a failing `educationSchema.test.ts` (blank fields valid; each range error message; `toEducationRequest` numbers) and failing `PublishVersionForm.test.tsx` cases: (a) on an EDUCATION_SAVINGS product the chooser offers both Cash-value plan and Education formula, and on TERM_LIFE it offers no Education formula; (b) choosing Education formula hides base rates, rating adjustments, loadings, cash values and with-profits, and the request sent has `ratingTable: []`, no `baseRates`, no `cashValue` and an `education` block equal to the sheet's figures; (c) choosing Cash-value plan on the same product still sends its rating rows and `education: null` → implement → pass. Run both from PowerShell. Then take a 150% screenshot of the step and check it against DESIGN.md (impeccable critique). Then commit with explicit paths: `feat(console): publish an education-formula version`.
- e2e: no existing spec covers EDUCATION_SAVINGS publishing (`grep -rn "EDUCATION" frontend/e2e`). If one does, update its kind choice in this task.

---

### Task 6: A sample product through the real API, and the step's verification

**Files:**
- Create: `backend/scripts/bumaco-education-demo.sh`, a copy of `elimu-education-demo.sh`'s top section (`api`, `jsonval`, `token_for`).

Steps:
- [ ] Create product `BUMACO-EDU-$SUFFIX` "Elimu Cover (test figures)", EDUCATION_SAVINGS, portfolio END.
- [ ] Publish with `education` = the sheet's assumptions, benefits DEATH/DISABILITY/CRITICAL_ILLNESS at `PERCENTAGE_OF_SUM_ASSURED` 75, payout maturity 100, eligibility 20–55 / 60–240 months, free-look 15 days and TIRA filing `TIRA/DEMO/BUMACO-EDU/0001`.
- [ ] POST `education-quote` with the sample (DOB 30 years ago, TARGET 100,000,000, 5 yrs, MONTHLY, AGENT, INSTALMENTS 4 × ANNUAL). `grep` the response for `1496276.53` and `27591412.77`, and exit non-zero otherwise.
- [ ] Run it with Docker Desktop and the dev backend up. Restart the backend after applying V36 to the dev DB by hand: `docker exec -i infra-postgres-1 psql -v ON_ERROR_STOP=1 -U postgres -d lifeplatform < backend/db-migrations/product/V36__education_terms.sql`, then restart the backend the documented way.
- [ ] `superpowers:verification-before-completion`. Re-run `-Dtest=EducationPricerTest,EducationBasisValidatorTest,ProductApiIntegrationTest,ProductContractTest`, the two vitest files and the demo script. Paste the outputs into the step summary.
- [ ] `superpowers:requesting-code-review` on `git diff main...education-formula-step1`. Check each finding against the code before acting on it (`superpowers:receiving-code-review`).
- [ ] Ask the user for the Excel confirmations: (CI+PTD Yes, 10 yrs, 50,000,000, 3% inflation, lump sum), (Budget 500,000, 5 yrs, lump sum), the Direct sale (100,000,000, 5 yrs, monthly, lump sum), and one quarterly + Direct + 3-year semi-annual-instalment case, which becomes the extra golden test in Task 1. Adjust nothing unless Excel disagrees.
- [ ] `superpowers:finishing-a-development-branch`: merge `--no-ff` to main and push (remote tinez11/Nlolo-LIMS) once the user agrees.

---

## Self-review (done while writing)

- **Spec coverage, Step 1 of the design:**
  - pricer → Task 1;
  - basis on the version + V36 → Task 3;
  - `quoteEducation` as the only computation → Task 4;
  - publish form via impeccable → Task 5;
  - seeded sample → Task 6;
  - golden test → Task 1, with the Excel confirmations in Task 6.
  - Choices on the case and policy, claims and instalments are Steps 2–4, with separate plans.
- **Deliberate differences from the sheet, each asserted in a test (the user to agree; the design doc's .09/.34 updated to match):**
  - `otherCosts` is the balancing part (18,487.33, not .34);
  - totals use the rounded instalment and premium: 110,365,651.08 (sheet .09), contributions 89,776,591.80, and annual premium 17,955,318.36 (sheet 17,955,318.39, from the unrounded premium × 12);
  - no semi-annual premium;
  - the sheet's premium escalation (Assumptions B21 / Cash Flow H) is left out: the sheet keeps it disabled, so H = 1.
- **Departures from the design doc (plan review 2026-12-17):** migration `V36__education_terms.sql` following `UnitLinkedTermsEntity` (the design said `V36__education_basis.sql` / `FuneralPremiumEntity`); entry ages and term read from `EligibilityBounds`, not duplicated in the basis; `quoteEducation` takes `ageAtEntry`; the sample is seeded by `bumaco-education-demo.sh` (the repo's demo-product pattern), not `seed-dev-data.sh`; a sales guard keeps the product unproposable until Step 2.
- **Types used later:** `EducationQuoteInput.Channel` maps from the case's sales channel in Step 2 (DIRECT and DIGITAL → DIRECT; AGENT, BROKER and BANCASSURANCE → AGENT). `EducationQuote.instalmentAmount` and `instalmentCount` are what Step 4 stores on the policy.

## As built (2026-12-17)

- **System rounding agreed by the user:** the totals above (.08, .33, 17,955,318.36) are the platform's, not the sheet's.
- **`education` is omitted, never null, on every other kind.** The contract's `oneOf` with null failed validation (it matched both branches), so `ProductVersionSpec.education` is a plain `$ref`; the console's `toApiRequest` leaves the key off.
- **The term stays in months** on the "Who can buy" step. The formula reads whole years, so the console and the server both refuse a term that is not a multiple of 12 (12 to 240).
- **No guard on return-for-amendment:** a case on a formula product can never be opened, so it can never be amended. Step 2 removes the guard on opening.
- **Hidden benefit rows:** choosing "Education formula" resets the benefit rows to one default row, so a row typed for another kind cannot block the publish with an error nobody can see. The request then replaces the rows with the formula's benefits.
