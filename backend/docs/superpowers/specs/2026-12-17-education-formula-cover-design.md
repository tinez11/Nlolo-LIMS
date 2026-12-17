# Plan: BUMACO-style Education Cover (formula pricing, riders, instalment payout)

## Context
The user uploaded `.scratch/education-annuity/reference/BUMACO_Education_Fixed_Premium - Copy.xlsx`, a provisional actuarial model of an education plan. It differs from today's education product in five ways:
1. **Pricing is a formula, not a rate card.** Premium = (PV fixed expenses + target × PV cost per 1 of cover) ÷ PV net-premium factor, from a monthly cash-flow projection (Cash Flow tab). It depends on term (5–20 yrs), payment frequency, channel (Agent vs Direct commission), riders chosen, inflation option and payout option, **not on age** (flat probabilities). There are two modes: Target (target → premium) and Budget (premium → target).
2. **Riders are chosen per customer:** PTD and CI, each priced only when ticked.
3. **On the first insured event** (death, or PTD/CI if chosen), the plan pays **75% of cover now**, premiums stop, and **the full education fund is still paid at maturity**. Today a settled claim closes the policy and cancels the maturity.
4. **Inflation protection** grows the maturity fund by (1+r)^term while the premium stays fixed.
5. **Maturity payout option:** a lump sum, or an **annuity certain** of N years at a chosen frequency, paid in advance from maturity. The instalment is fund ÷ annuity-due factor at 7%, so the extra interest is built into the fixed instalment. It is paid to the beneficiary if the parent has died. Today nothing can be paid after the maturity date.

**User decisions (2026-12-17):**
- Use the same formula as the sheet, with the assumptions editable per product version.
- **Every option is chosen per policy** (PTD, CI, inflation, lump sum or instalments, budget mode). The quotation calculator and underwriting must handle all of them.
- After the parent's death, the 75% and the education money go to the **named beneficiary**.
- The figures are **for testing only** and are seeded as sample data; the actuary confirms them before sale.

Reference sample (sheet defaults: age 30, 5 yrs, target 100,000,000, monthly, Agent, no riders, annuity 4 yrs annual) — these become the golden test:
- Premium **1,496,276.53**, made up of savings 1,418,251.63 + death 59,537.57 + other costs 18,487.33 (system rounding, agreed 2026-12-17: the parts add up to the premium; sheet 18,487.34).
- Immediate death benefit 75,000,000.
- Instalment **27,591,412.77** × 4 = 110,365,651.08 (system rounding: four paid instalments; sheet 110,365,651.09).
- PV profit margin 5.00%.

## Approach (6 build steps, each merged separately)

### Step 1 — Pricing engine + assumptions on the product (backend)
- New pure class `product/domain/EducationPricer.java`. It replicates the sheet's Assumptions, Cash Flow (240 months) and Annuity Schedule (120 instalments), using the same timing: premiums in advance, claims at month-end, hazard = −ln(1−q)/12, first event only.
  - **Inputs:** term, frequency, channel, PTD, CI, inflation rate, maturity option (LUMP_SUM or INSTALMENTS + years + frequency), mode (TARGET or BUDGET) + amount.
  - **Outputs:** premium per payment and the 5-part breakdown, total contributions, immediate benefit, maturity fund, instalment amount, count and total interest, PV profit and margin.
  - Pure and static, like `FuneralQuoter` / `PayoutPlanValidator`.
- New record `product/api/EducationBasis.java` (discount rate, profit margin, expenses, expense inflation, collection %, q death/PTD/CI, immediate fraction 75%, commission by savings/protection × first/renewal, capital allowance, annuity crediting rate, entry age 20–55, term 5–20). Stored per version: migration `product/V36__education_basis.sql`, following `product/domain/FuneralPremiumEntity`.
- `ProductApi.quoteEducation(versionId, EducationQuoteInput)` and `resolveEducationBasis(versionId)` in `product/application/ProductApiImpl.java`. This is the **only** computation, reused by every quote and by issuance.
- Publish form (`frontend/src/features/products/PublishVersionForm.tsx` + `publishVersionSchema.ts`): a "Pricing" step for EDUCATION_SAVINGS with an "Education formula" choice and its assumption fields, prefilled from the sheet. Runs through the impeccable skill and follows DESIGN.md.
- Seed: a sample product "Elimu Cover (test figures)" using the sheet's assumptions, in `backend/scripts/seed-dev-data.sh` (via `seed-lib.sh`).

### Step 2 — Choices on the quote, the case and the policy
- `underwriting/domain/EducationChoiceEntity.java` + `underwriting/application/EducationChoices.java`, copying `UnitLinkedChoiceEntity` / `UnitLinkedChoices`. Migration `underwriting/V25__education_choice.sql`. Carried on `AcceptedQuotation` so the agent's quote is what the underwriter sees, and editable on return-for-amendment.
- Quotation calculator and pages: `QuotationCalculatorPage.tsx`, `QuotationPreview.tsx`, `SubmitProposalPage.tsx`, `AgentProposalPage.tsx`, `AcceptedQuotationPanel.tsx`, `UnderwritingCaseDetailPage.tsx`.
  - A product with an education basis shows: Target/Budget, amount, term, frequency, PTD, CI, inflation % and payout option (lump sum, or instalments: years + frequency).
  - It shows live figures from `quoteEducation`.
  - The sale channel already on the case (`UnderwritingCase.sales_channel`) picks Agent or Direct commission.
- Issuance: in `policy/application/UnderwritingDecisionEventListener.java`, a version with an education basis is priced by `quoteEducation`, not by the per-mille rate. Underwriting loading still applies on top, as today.
- Policy keeps the terms: migration `policy/V46__education_terms.sql` (choices, immediate benefit, maturity fund, instalment amount and count). Coverage rows at issue: DEATH 75%, PTD and CI 75% only if chosen, MATURITY = enhanced fund.
- Public quote and customer portal: `CustomerProducts.java` and `QuotationDocuments.java` call `quoteEducation` for these versions.

### Step 3 — "Pay 75%, stop premiums, keep the education fund"
- In `policy/application/PolicyApiImpl.dischargeForSettledClaim`, add a branch for education-basis policies: on the first settled DEATH, PTD or CI claim, end the other event covers (first event only) and publish `policy.PremiumsEnded`. Billing (`BillingApiImpl.endBillingAfter`) and reinsurance already handle this event (funeral FREE_COVER precedent). **Do not** call `closeAsSurrendered`; the policy stays in force to maturity.
- In `benefitpayout/application/ClaimEventListener.java` (which today calls `cancelFuture` from the date of death), skip the maturity and instalments of these policies. Instead flag them "pay the beneficiary". `BenefitPayoutApiImpl.review` already asks the reviewer for the payee's mobile-money number, so the flag only shows the beneficiaries' details to the reviewer. Maturity rows need no proof of life. No stream redirect is needed.
- `claimableCover`: refuse a second event claim on the same policy, naming the rule.

### Step 4 — Maturity instalments (annuity certain)
- New `PayoutKind.MATURITY_INSTALMENT`. When the policy chose instalments, `benefitpayout/domain/ScheduleExpander.java` dates N instalments from the maturity date (the first on maturity, then every 12/f months) at the fixed amount stored at issue. This is the one kind allowed after the maturity date. Not life-contingent, so no proof of life; it goes to the beneficiary if the parent has died.
- Keep the codebase rule (`BenefitPayoutApiImpl.matureIfEndOfTerm`): when the first maturity amount falls due, cover ends and the policy is MATURED. Later instalments keep paying on the matured policy, and the policy page shows "Education instalments: 2 of 4 paid". **Check first:** `PayoutDueDrain` and `cancelFuture` must not cancel instalments on a MATURED policy (they cancel on PROPOSED today), and `hasScheduledMaturity` must count MATURITY_INSTALMENT so a hand-filed maturity claim is still refused.
- Ledger: the same posting as a maturity payout, per instalment, using the existing payout journal words.

### Step 5 — Quotation document matching the sheet's "Customer Quotation" tab
- In `omnichannel/application/QuotationDocuments.java` (plus the agent prospect PDF), add the "What you pay" breakdown, "Protection for your family" (75% figures and the rule sentence) and "How you receive your education money". Follow the existing PDF layout exactly (user rule: no new designs).

### Step 6 — Docs
- Update `backend/docs/education-product-setup-guide.md` with a section for this formula product, and add the terms (immediate benefit, education continuation, annuity certain) to `CONTEXT.md`.

## How the work is run (skills)
- **Before code:** `superpowers:writing-plans` turns this plan into a detailed task plan at `backend/docs/superpowers/specs/` + `plans/`, the same place as product steps 2–6. Then the plan is **reviewed against the current codebase** with `superpowers:requesting-code-review`, and its findings are checked, not taken on trust (`superpowers:receiving-code-review`), before any code is written.
- **Each step:** start a branch off main (`superpowers:using-git-worktrees` or a plain branch); build test-first (`superpowers:test-driven-development`, starting with the golden pricing test); work through the tasks (`superpowers:executing-plans`, done directly, not by subagents — the user's standing preference); `superpowers:verification-before-completion` before saying a step is done; `superpowers:requesting-code-review` on the step's diff; then `superpowers:finishing-a-development-branch` (merge --no-ff, push main).
- **At the end:** a solo review of the whole branch (bugs live in the seams), plus the full e2e.
- **All frontend work** (publish form pricing step, calculator, proposal and case pages, policy page instalments) goes through the **impeccable** skill and follows `DESIGN.md` and `.impeccable/design.json`:
  - Navy ink and tide-teal tokens, white record cards on the mist page, slate labels.
  - The existing form, step and DetailLayout patterns; plain-language copy.
  - Screenshots checked at 150%. No new fonts or colours.
  - PDFs keep the existing quotation layout.
- A UI change breaks e2e tests that use the screen names, so the affected e2e specs are updated in the same step.

## Reuse (do not rebuild)
- Pure-domain quoter pattern: `product/domain/FuneralQuoter.java`
- Per-case choices pattern: `underwriting/application/UnitLinkedChoices.java`
- Premium stop: `policy.PremiumsEnded` → `BillingApiImpl.endBillingAfter`
- Payee typed at review: `BenefitPayoutApiImpl.review` (mobile-money payee, normalised)
- Payout dating: `ScheduleExpander`, `PayoutArithmetic`

## Open points to raise during the build (not blocking)
- The sheet has **no lapse or surrender model**. If the parent stops paying, I propose the normal grace → lapse, with no cash value, until the actuary gives values.
- **Age doesn't change the price** (flat rates; the sheet's note 10). The actuary should confirm.
- Reserve/IFRS 17 treatment during the instalment years; reinsurance of the 75% risk; tax withholding on instalments (the existing withholding rules apply).

## Verification
- **Golden test** `EducationPricerTest`: the sheet sample must reproduce premium 1,496,276.53, the breakdown, instalment 27,591,412.77, total 110,365,651.08 and margin 5.00% to the cent. Before Step 1 is finished, I'll ask the user for 3 more sheet results (CI+PTD Yes; inflation 3%; Budget 500,000 lump sum) to add as golden cases.
- **Affected tests only** within each step (`-Dtest=...` for product, underwriting, policy, benefitpayout, claims), run with the host `./mvnw` and JAVA_HOME jdk-21. The full backend suite is not run at each step.
- **Vitest** for the touched form and calculator files, run from PowerShell (uppercase `C:`).
- **New migrations** are applied to the dev DB by hand, then the backend is restarted.
- **Live run** after Step 4: agent quotes Elimu Cover with CI + 4-yr instalments → proposal → accept → issue → pay first premium (cover-started SMS) → register a death claim → 75% paid, premiums stop, maturity instalments still scheduled to the beneficiary.
- **One new e2e spec** for that flow; the full e2e only at the end of the milestone (`npm run test:e2e`, workers 1).
