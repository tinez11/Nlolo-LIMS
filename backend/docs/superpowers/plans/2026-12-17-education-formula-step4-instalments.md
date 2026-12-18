# Education Formula Cover, Step 4 — the education money in instalments — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans, inline, no subagents (the user's standing preference). Steps use checkbox (`- [ ]`) syntax.

**Goal:** A policy whose customer chose instalments is paid its education money as the fixed instalments the formula priced — the first on the maturity date, then every 12/f months, N in all — each paid even though the policy is MATURED by then, to the beneficiary if the parent has died; and one live run proves the whole product end to end on the dev stack.

**Architecture:** benefitpayout only. Each instalment is an ordinary `MATURITY` payout row (decision below), so the ledger, withholding, claims and the Step 3 death rule treat it exactly as the maturity it is. Issuance's schedule writes N rows instead of one; `fallDue` accepts a MATURED policy for a maturity row dated after the policy's maturity date. The console shows progress on the policy's Education plan card.

**Tech Stack:** Spring Boot modular monolith, Postgres, React + vitest.

## Global Constraints

- Branch `education-formula-step4` off `education-formula-step3` (88d6739b). No merge and no full checks until the whole plan is finished (user, 2026-12-17). Affected classes and affected vitest only.
- Host Maven (`JAVA_HOME=~/.jdks/jdk-21.0.12.1+1`, `./mvnw -B -o -q test -Dtest=...`); one heavy run at a time; vitest from PowerShell with `C:`.
- Commit explicit paths; `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Frontend: impeccable skill + DESIGN.md; existing Panel/Field; check the BUILT preview (rolldown trap: Steps 2 and 3).
- Never print `SMS_GATEWAY_AUTHORIZATION`; never widen the SMS allowlist.

## Decision: instalments are MATURITY rows, not a new kind

The approved plan named a new `PayoutKind.MATURITY_INSTALMENT`. Verified against the code, a new kind would have to be added to: the product enum and its YAML enums, the `payout_instalment` and `withholding_rule` CHECKs (benefitpayout V5 style), every ledger posting rule keyed on the kind, withholding, `hasScheduledMaturity`, the console's kind labels — and the Step 3 death rule, which keeps only MATURITY rows. As `MATURITY` rows, every one of those already does the right thing: each instalment posts as a maturity payout, is taxed as one, blocks a hand-filed maturity claim, owes no proof of life, and survives a death for the beneficiary. The only thing a MATURITY row does not do today is fall due after the policy matured (below). Raise this deviation with the user in the hand-over.

## What exists (verified at 88d6739b)

- `BenefitPayoutApiImpl.expandForIssuedPolicy` (Step 2): one MATURITY row from the version's 100% row, its amount replaced by `PolicyEducationTermsView.maturityFund` for an education version. `PolicyEducationTermsView` has `payout`, `instalmentYears`, `instalmentFrequency` (ANNUAL / SEMI_ANNUAL / QUARTERLY / MONTHLY), `instalmentAmount`, `instalmentCount`.
- `fallDue` (line ~222): `PAYABLE = {ACTIVE, REINSTATED, PAID_UP, SUSPENDED}`; any other status cancels the row ("Policy is X on the due date"). **After the first instalment `matureIfEndOfTerm` marks the policy MATURED, so every later instalment would be cancelled.**
- `matureIfEndOfTerm`: MATURITY or RETURN_OF_PREMIUM → `policyApi.markMatured` (idempotent).
- `onDeathClaimApproved` (Step 3) keeps every MATURITY row from the death and marks it `paysBeneficiary`.
- The pricer: `count = instalmentYears × paymentsPerYear` (≤ 120), the first paid on the maturity date ("annuity-due"), `instalmentAmount` fixed.

## File structure

| File | Change |
|---|---|
| `benefitpayout/application/BenefitPayoutApiImpl.java` | N maturity rows for an education plan paid in instalments; MATURED payable for a maturity row after the maturity date |
| `policy/EducationIssuanceIntegrationTest.java` | instalment schedule + a later instalment falling due on a MATURED policy |
| `frontend/src/features/policies/EducationTermsPanel.tsx` (+ test) | "Paid so far: k of N" |
| `backend/scripts/bumaco-education-demo.sh` | the live run (sell with instalments, pay the first premium, settle a death claim, check) |

---

### Task 1: The instalment schedule, and instalments after maturity

**Interfaces:** consumes `PolicyApi.educationTerms(policyNumber)` (version-gated). Produces no new API.

- [ ] **Step 1: Failing tests** in `EducationIssuanceIntegrationTest` (it sells real education policies):

```java
/** Step 4: instalments -- the first on the maturity date, then every 12/f months, at the priced amount. */
@Test
void instalmentsAreScheduledFromTheMaturityDate() {
    UUID tenant = UUID.randomUUID();
    Sold sold = sell(tenant, DecisionOutcome.ACCEPT, null, new EducationChoice(EducationQuoteInput.Mode.TARGET,
        TARGET, false, false, null, EducationQuoteInput.Payout.INSTALMENTS, 4, PayoutFrequency.ANNUAL));
    PolicyView policy = asTenant(tenant, () -> policyApi.getPolicy(sold.policyNumber()));
    List<PayoutInstalmentView> maturities = asTenant(tenant, () -> benefitPayoutApi.listForPolicy(sold.policyNumber()))
        .stream().filter(i -> i.kind() == PayoutKind.MATURITY)
        .sorted(Comparator.comparing(PayoutInstalmentView::dueDate)).toList();
    assertThat(maturities).hasSize(4);
    assertThat(maturities).extracting(PayoutInstalmentView::dueDate).containsExactly(policy.maturityDate(),
        policy.maturityDate().plusYears(1), policy.maturityDate().plusYears(2), policy.maturityDate().plusYears(3));
    assertThat(maturities).allSatisfy(m -> assertThat(m.originalAmount()).isEqualByComparingTo(sold.formula().instalmentAmount()));
}

/** Step 4: a later instalment falls due on the MATURED policy instead of being cancelled. */
@Test
void aLaterInstalmentFallsDueOnTheMaturedPolicy() {
    UUID tenant = UUID.randomUUID();
    Sold sold = sell(tenant, ..same choice..);
    asTenant(tenant, () -> { policyApi.activateOnFirstPremium(sold.policyNumber()); return null; });
    List<PayoutInstalmentView> m = sortedMaturities(tenant, sold.policyNumber());
    // Bring the first two due dates to today (the drain dates them; the test moves them), then fall due in order.
    jdbc.update("UPDATE benefitpayout.payout_instalment SET due_date = CURRENT_DATE WHERE instalment_id IN (?, ?)",
        m.get(0).instalmentId(), m.get(1).instalmentId());
    // Premiums are owed up to the maturity; waive them for the test by ending premiums at the issue date.
    asTenant(tenant, () -> { payouts.endPremiumsAfter(sold.policyNumber(), LocalDate.now(), true); return null; });
    asTenant(tenant, () -> { payouts.fallDue(m.get(0).instalmentId()); return null; });
    assertThat(asTenant(tenant, () -> policyApi.getPolicy(sold.policyNumber())).status()).isEqualTo(PolicyStatus.MATURED);
    asTenant(tenant, () -> { payouts.fallDue(m.get(1).instalmentId()); return null; });
    assertThat(sortedMaturities(tenant, sold.policyNumber()).get(1).status()).isEqualTo(InstalmentStatus.DUE);
}
```
Write `sortedMaturities` as a helper (the sort above). The second test moves the *due dates* to today but the policy's maturity date stays in the future; the rule in Step 3 below must therefore key on **the instalment's place in the education schedule**, not only on `dueDate > maturityDate`. Use: on a MATURED policy, a MATURITY row is payable when the policy's education terms say INSTALMENTS (an education plan paid in instalments matures on its first and pays the rest after). Assert the cancellation still happens for a lump-sum education plan's (impossible second) row — no test needed; there is only one row.

- [ ] **Step 2: Run; expect FAIL** (one row; second cancelled "Policy is MATURED on the due date").
- [ ] **Step 3: Implement** in `BenefitPayoutApiImpl`:

`expandForIssuedPolicy` — after reading `educationFund`, read the terms once:
```java
Optional<PolicyEducationTermsView> education = productApi.resolveEducationBasis(productVersionId).education()
    ? policyApi.educationTerms(policyNumber) : Optional.empty();
```
replace the Step 2 `educationFund` with `education.map(PolicyEducationTermsView::maturityFund)`, and in the loop, for the MATURITY row when `education` says INSTALMENTS, save `instalmentCount` rows instead of one:
```java
if (p.kind() == PayoutKind.MATURITY && education.filter(t -> "INSTALMENTS".equals(t.payout())).isPresent()) {
    PolicyEducationTermsView t = education.get();
    int months = 12 / paymentsPerYear(t.instalmentFrequency());
    for (int k = 0; k < t.instalmentCount(); k++) {
        instalments.save(new PayoutInstalment(tenantId, policyNumber, p.kind(), p.rowOrder(), null,
            p.dueDate().plusMonths((long) k * months), t.instalmentAmount(), policy.sumAssuredCurrency()));
    }
    continue;
}
```
with `paymentsPerYear`: ANNUAL 1, SEMI_ANNUAL 2, QUARTERLY 4, MONTHLY 12 (throw on anything else). Dates from the maturity date with `plusMonths(k × months)` from the SAME base (no stepping), as billing counts (month-end drift lesson, 36d5a84a).

`fallDue` — before the `PAYABLE` check:
```java
// An education plan paid in instalments (Step 4) matures on its first and pays the rest on the MATURED policy.
boolean educationInstalment = "MATURED".equals(policyStatus) && i.kind() == PayoutKind.MATURITY
    && productApi.resolveEducationBasis(policy.productVersionId()).education()
    && policyApi.educationTerms(i.getPolicyNumber()).map(t -> "INSTALMENTS".equals(t.payout())).orElse(false);
if (!PAYABLE.contains(policyStatus) && !educationInstalment) { ...cancel as now... }
```
Premiums: an education policy is paid for its whole term, so the tally's paying end is the maturity date; later instalments compare against `min(premiumPayingUntil, dueDate)` and are held only if premiums before the maturity are unpaid — the correct rule.

- [ ] **Step 4: Run** `EducationIssuanceIntegrationTest`, `PayoutLifecycleIntegrationTest`, `BenefitPayoutApiIntegrationTest`, `PayoutDrainIntegrationTest`, `ModularityTests`. PASS.
- [ ] **Step 5: Commit** `feat(benefitpayout): an education plan's money in instalments, paid after it matures`.

### Task 2: The policy card shows the instalments

- [ ] `EducationTermsPanel`: on a plan paid in instalments, read the policy's payouts (`listPolicyPayouts`, the call PayoutsPanel uses) and add a `Field` "Paid so far" → "{k} of {N} instalments" where k counts MATURITY rows with status PAID — a count of server rows, not arithmetic on money. Test both states.
- [ ] Vitest `src/features/policies`; tsc; eslint; build the preview and look at the card at 150%.
- [ ] Commit `feat(console): the education card counts the instalments paid`.

### Task 3: The live run (the approved plan's end-to-end check, owed since Step 3)

- [ ] Extend `bumaco-education-demo.sh` after Step 7 (or a second script `bumaco-education-claim-demo.sh` if the first grows too long): sell a second plan with CI and **4 yearly instalments**; pay its first premium the way `seed-dev-data.sh` Step 7 does (`POST /invoices/{id}/payment-request` with `payerRef`, then `staff.finance-approver` approves the waiting receipt); register a DEATH claim (staff, `POST /claims`, today); assess (`staff.assessor`); settle (`staff.manager`, approved amount = 75,000,000, `payeeRef` a dev number on the allowlist only if SMS is live — otherwise any valid +255 number: payouts go to the mock rail); wait for the claim to be SETTLED. Then check over REST:
  - the policy is ACTIVE (not SURRENDERED);
  - `GET /policies/{n}/education-terms` has `eventDate`;
  - no invoice is DUE/OVERDUE (`GET /policies/{n}/invoices`);
  - the policy's payouts list 4 MATURITY rows, each `paysBeneficiary: true`, none CANCELLED.
- [ ] Run it; record the output in the as-built notes; screenshot the policy card at 150%.

### Task 4: Step close

- [ ] Solo review of `git diff education-formula-step3...education-formula-step4`; as-built notes; memory. No merge (user).

## Plan review (2026-12-17): one reviewer against the code at 88d6739b; findings re-checked

The MATURITY-rows decision held in every consumer checked (ledger and payment keyed per instalment, withholding per payout by due date, loan netting idempotent and short-circuited with no cash value, bonus refused for education, `markMatured` idempotent, the drain picks SCHEDULED rows whatever the status, nothing listens to PolicyMatured in benefitpayout, `premiumPayingUntil` = maturity date). Changes:

1. **Blocker, Task 1 test 2:** `UNIQUE (policy_number, row_order, due_date)` (benefitpayout V1:65) — moving two instalments to the same date violates it. Use `CURRENT_DATE - 1` and `CURRENT_DATE`.
2. Task 1: use `PayoutFrequency.valueOf(t.instalmentFrequency()).monthsApart()` (product/api/PayoutFrequency.java), not a new helper.
3. Task 2: read the payouts through `useBenefitPayoutStore` (`byPolicy`/`loadForPolicy`, as PayoutsPanel does), sharing one fetch.
4. The `BENEFIT_PAID` SMS goes to the **holder** on every PayoutPaid (CustomerNoticeListener:79-82): after a death, the deceased parent's number gets N texts and the beneficiary none. **USER DECISION (question 5).**
5. If the first instalment is held for premium arrears, the policy still matures and all N instalments wait on the same arrears (already true of a lump sum). Known limit.
6. Task 3: `staff.assessor` registers (`claims.register`) and assesses; `staff.manager` settles; mint those tokens plus `staff.finance-approver` for the receipt; assessment `recommendedAmount` 75,000,000; `claimantPartyId` a beneficiary party, not the deceased; SETTLED follows automatically on the mock rail — poll `GET /claims/{id}`.
7. `investmentComponent` is the whole gross on every MATURITY payout (BenefitPayoutApiImpl:536), so the annuity-certain interest books as investment component. Tied to question 4.

## User decisions (2026-12-17: "1a 2a 3b 4a 5a") and the tasks they add

1. **1a** — instalments are MATURITY rows (as above).
2. **2a** — staff record a death on a matured education plan, and every unpaid instalment goes to the beneficiary.
3. **3b** — the reports keep the instalment years as money still owed, not "matured = ended".
4. **4a** — the interest stays inside each instalment (no separate ledger line).
5. **5a** — after a death the "we have paid" SMS goes to the beneficiary at the payout's own number.

**Design (verified against the code):**

- **Policy V48** on `policy.education_terms`: `payouts_remaining INTEGER`, `payouts_ended_on DATE`, `parent_died_on DATE` (re-runnable).
  - `markMatured` on an education plan paid in instalments adds `inPayment: true`, `instalmentAmount`, `instalmentFrequency` and `payoutsRemaining` (= instalmentCount) to `policy.PolicyMatured`.
  - New `PolicyApi.recordEducationPayoutsRemaining(policyNumber, remaining, asOf)`. It is idempotent: it sets the value and publishes `policy.EducationInstalmentPaid {policyNumber, remaining, instalmentAmount, paidAt}` only when the value changes. At 0 it also sets `payouts_ended_on` and publishes `policy.EducationPayoutsEnded {policyNumber, endedAt}`.
  - New `PolicyApi.recordEducationParentDeath(policyNumber, dateOfDeath, recordedBy)`. It accepts only a MATURED education plan paid in instalments with instalments still to pay; before maturity a death is a claim (Step 3). It stores `parent_died_on`, publishes `policy.EducationParentDied`, and is exposed as `POST /policies/{n}/education-parent-death` (staff, `policies.service`).
- **benefitpayout:**
  - `markPaid` on a MATURITY row of such a plan counts the rows not PAID and not CANCELLED, then calls `recordEducationPayoutsRemaining`.
  - It hears `policy.EducationParentDied` and flags every unpaid MATURITY row `paysBeneficiary`.
  - `PayoutPaid` gains `paysBeneficiary` and `payeeRef` for 5a.
- **finaccounting `EnginePolicySnapshots`** (the IFRS 17 extract's in-force list):
  - `PolicyMatured` with `inPayment` sets status `IN_PAYMENT`, premium 0, `sum_assured` = instalment × remaining, `premium_frequency` = instalment frequency.
  - `EducationInstalmentPaid` restates `sum_assured`; `EducationPayoutsEnded` sets `MATURED`.
  - `inForce` includes `IN_PAYMENT`. **The actuary's engine must accept the new status `IN_PAYMENT`** (policies sheet, I5a spec): tell the user.
- **regreporting:** `PolicyMatured` with `inPayment` records no matured movement; `EducationPayoutsEnded` records it, in the quarter it ends.
- **communication:** a new `NotificationApi.notifyNumber(eventId, holderPartyId, phone, policyNumber, templateKey, values)`. It dedups on the event, renders the template in the holder's language, sends to the number, and records the dispatch under the holder for the audit trail. `CustomerNoticeListener` uses it when `paysBeneficiary`.
- **Console:**
  - The Education plan card shows "Paid so far k of N".
  - "Record the parent's death" (date, confirm) on a matured instalment plan.
  - "Parent died on X: the instalments go to the beneficiary".

**Task order:** T1 schedule + payable after maturity → T2 policy V48 + events + REST → T3 benefitpayout countdown, death flag, PayoutPaid payload → T4 reports (finaccounting, regreporting) → T5 SMS → T6 console → T7 live run → T8 close.

## As built (2026-12-17)

- c8cec3d9 T1: N MATURITY rows from the maturity date (`PayoutFrequency.monthsApart`); MATURED is payable for an education instalment plan's maturity rows. Red check: without the rule the 2nd instalment was CANCELLED.
- 975fcfd2 T2+T3: policy V48; `PolicyMatured` carries inPayment / payoutsRemaining / instalment amount and frequency; `recordEducationPayoutsRemaining` → `EducationInstalmentPaid`, then `EducationPayoutsEnded`; `recordEducationParentDeath` (`POST /policies/{n}/education-parent-death`; refused before maturity) → `EducationParentDied` → unpaid rows `paysBeneficiary`; `PayoutPaid` carries `paysBeneficiary` + `payeeRef`.
- f3cd9569 T4: IFRS 17 snapshot `IN_PAYMENT` (premium 0, sum assured = instalment × remaining, restated, MATURED after the last); regulator returns mature it in the quarter the last instalment is paid.
- 377c6f21 T5: `NotificationApi.notifyNumber`; a beneficiary payout's BENEFIT_PAID SMS goes to its payee number.
- fef29540 T6: Education plan card — instalments still to pay, parent's death, "Record the parent's death". **vite.config root cause:** the React `codeSplitting` group added in Step 2 bundled React twice (two `__COMPILER_RUNTIME={`); removed, `strictExecutionOrder` alone; one copy; every screen renders.
- T7 live run (`scripts/bumaco-education-claim-demo.sh`, POL-AC8577B1): plan with CI and 4 yearly instalments sold, first premium through the mock rail with second-person confirmation, death claim registered, assessed and settled at 75,000,000 → claim SETTLED, policy ACTIVE, claim recorded, 0 unpaid invoices, 4 instalments scheduled, all for the beneficiary, none cancelled. All 7 checks pass.
- Tests run (affected only, per the user): EducationIssuanceIntegrationTest 9, EngineCycleIntegrationTest 9, FreeLookMovementTest 5, ProjectionEndToEndTest 2, NotificationApiIntegrationTest 17, PayoutLifecycle 8, BenefitPayoutApi 2, BenefitPayoutContract 10, PayoutDrain 4, PolicyContract 61, PolicyClaimClosure 14, ClaimSettlementEndToEnd 13, RLS coverage, ModularityTests — all pass. Vitest policies + payouts 292.

## Known limits (raise in the hand-over)

Superseded by the user's decisions: the reports (3b) and a death in the instalment years (2a) are now handled. What remains:

- After maturity the policy is MATURED while instalments are still owed: IFRS 17 projections, regulatory reports and reinsurance treat it as ended (the instalments are a liability they do not show). The annuity-certain interest (instalments sum above the fund) posts as maturity payouts with no separate interest line.
- A parent who dies DURING the instalment years: no claim is possible on a matured policy, so the remaining instalments are not flagged for the beneficiary automatically — the reviewer changes the payee by hand.
