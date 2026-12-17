# Education Formula Cover, Step 3 — "Pay 75%, stop premiums, keep the education fund" Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. **This project runs it inline (superpowers:executing-plans), no subagents, by the user's standing preference.**

**Goal:** On an education-formula policy, the first settled death, disability or critical-illness claim pays its 75% and leaves the policy in force: premiums stop, the other event covers end, a second event claim is refused by name, and the education money is still paid at maturity — to the named beneficiary if the parent died.

**Architecture:** Three seams change, each in its owning module. **policy**: `dischargeForSettledClaim` gains an education branch (record the event on `policy.education_terms`, end the event covers, publish `policy.PremiumsEnded`, never close), and `claimableCover` refuses a second event. **benefitpayout**: a DEATH `claims.ClaimApproved` on an education policy keeps the MATURITY instalment and marks it "pays the beneficiary" instead of cancelling it; `policy.PremiumsEnded` cuts the premium tally back, so the maturity is not held for premiums nobody owes. **console**: the payout review says who to pay; the policy's Education plan card says the claim was paid.

**Tech Stack:** Spring Boot modular monolith (Spring Modulith), Postgres + RLS, Flyway-style hand-listed migrations in tests, React + react-hook-form + vitest.

## Global Constraints

- Branch `education-formula-step3`, off `education-formula-step2` (b2732791). Nothing is merged until the whole plan (Steps 1–6) is done (user, 2026-12-17).
- **No full backend suite and no full e2e in this step** (user, 2026-12-17: "full checks after the whole plan is finished"). Run the affected test classes and the affected vitest files only.
- Host Maven only: `export JAVA_HOME=~/.jdks/jdk-21.0.12.1+1 && ./mvnw -B -o -q test -Dtest=...`. One heavy run at a time. No backend edits while e2e runs.
- Vitest from PowerShell with an uppercase `C:` working directory.
- New migrations: add to each test class's OWN list (never `FuneralTestMigrations.ALL`), and apply to the dev DB by hand with `docker exec -i infra-postgres-1 psql -v ON_ERROR_STOP=1 -U postgres -d lifeplatform < file`, then restart the backend.
- Commit explicit paths only (`git commit -- paths`). End messages with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Frontend through the impeccable skill and DESIGN.md: existing `Panel`/`Field` components, no new colours or fonts, plain words, check the BUILT preview (rolldown trap, Step 2).
- Do NOT change `dischargeForSettledClaim`'s signature: 18 test call sites and two production callers use it.
- First event only (approved plan): one of death, disability, critical illness is ever paid on an education policy.

## What exists (verified against the code at b2732791)

- `PolicyApiImpl.dischargeForSettledClaim(policyNumber, policyMemberId, coveredLifeId, dateOfEvent, claimId, dischargedBy)` (line ~2289) — called by `ClaimsApiImpl.closePolicyForSettledClaim` and `claims.PaymentEventListener` for every non-MATURITY settled claim. Branches: group funeral scheme, funeral (FREE_COVER publishes `policy.PremiumsEnded` with `after`, `reason`), group scheme, else `closeAsSurrendered` → `PolicySurrendered` → benefitpayout `cancelFuture(BEGINNING)`. **An education policy today falls to `closeAsSurrendered`: the policy closes and its maturity is cancelled.**
- `PolicyApiImpl.claimableCover(...)` (line ~2156): the individual branch values the claim from the ACTIVE coverage row of the claim's benefit type. An education policy's DEATH row is 75% of the target (Step 2), so the claim already pays 75%.
- `policy.domain.Coverage` has `active` but no method to end it.
- `policy.education_terms` (V46): `GRANT SELECT, INSERT` only.
- `benefitpayout.ClaimEventListener`: on `claims.ClaimApproved` with `claimType == DEATH`, `api.cancelFuture(policyNumber, dateOfEvent, "Death claim approved")` — cancels every non-ANNUITY instalment from the death, MATURITY included.
- `PayoutInstalment.needsProofOfLife()` is SURVIVAL/INCOME/ANNUITY only: a MATURITY owes none. Good.
- `PremiumTally.isPaidUpTo(payoutDate)` counts premiums due up to `min(premiumPayingUntil, payoutDate)`. benefitpayout does NOT listen for `policy.PremiumsEnded` (billing and reinsurance do). **So after premiums stop, a maturity is held ON_HOLD for premiums nobody owes.**
- `BenefitPayoutApiImpl.recordPremium` releases held instalments once paid up — the release logic to reuse.
- Latest migrations: policy V46, benefitpayout V6.

## File structure

| File | Responsibility |
|---|---|
| `db-migrations/policy/V47__education_event.sql` (new) | `event_date`, `event_claim_id` on `policy.education_terms`; UPDATE grant |
| `policy/domain/PolicyEducationTerms.java` | `recordEvent(claimId, date)`; event fields in the view |
| `policy/api/PolicyEducationTermsView.java` | + `eventDate`, `eventClaimId` |
| `policy/domain/Coverage.java` | `end()` |
| `policy/application/EducationTerms.java` | `dischargeForEvent`, `refuseSecondEvent` |
| `policy/application/PolicyApiImpl.java` | education branch in `dischargeForSettledClaim`; rule in `claimableCover` |
| `api/openapi/openapi-policy.yaml` | the two new fields |
| `db-migrations/benefitpayout/V7__pays_beneficiary.sql` (new) | `pays_beneficiary` on `benefitpayout.payout_instalment` |
| `benefitpayout/domain/PayoutInstalment.java`, `PremiumTally.java` | `payBeneficiary()`; `endPremiumsAfter(date)` |
| `benefitpayout/application/BenefitPayoutApiImpl.java` | `onDeathClaimApproved`, `endPremiumsAfter` |
| `benefitpayout/application/ClaimEventListener.java`, `PolicyEventListener.java` | route DEATH approval; hear `policy.PremiumsEnded` |
| `benefitpayout/api/PayoutInstalmentView.java`, `Views.java`, `openapi-benefitpayout.yaml` | `paysBeneficiary` |
| `frontend/src/features/payouts/PayoutPage.tsx` | "Pay the beneficiary" note |
| `frontend/src/features/policies/EducationTermsPanel.tsx` (+test) | "Claim paid" line |
| Tests | `policy/EducationIssuanceIntegrationTest` (extend), `benefitpayout` test (new class `EducationPayoutIntegrationTest`) |

---

## Part A — backend

### Task 1: The policy stays in force after its one claim (policy V47)

**Files:**
- Create: `backend/db-migrations/policy/V47__education_event.sql`
- Modify: `policy/domain/Coverage.java`, `policy/domain/PolicyEducationTerms.java`, `policy/api/PolicyEducationTermsView.java`, `policy/application/EducationTerms.java`, `policy/application/PolicyApiImpl.java` (`dischargeForSettledClaim`, `claimableCover`), `api/openapi/openapi-policy.yaml`
- Test: `backend/src/test/java/tz/co/nlolo/lifeplatform/policy/EducationIssuanceIntegrationTest.java` (add V47 to its list)

**Interfaces:**
- Produces: `PolicyEducationTermsView(..., BigDecimal formulaPremium, LocalDate eventDate, UUID eventClaimId)` — two trailing fields, null until a claim is paid. `policy.PremiumsEnded` payload `{policyNumber, after: dateOfEvent, reason}` (the funeral shape).

- [ ] **Step 1: Migration.**

```sql
-- db-migrations/policy/V47__education_event.sql
-- The one insured event an education plan pays (education formula cover, Step 3, 2026-12-17): the first settled
-- death, disability or critical-illness claim. Recorded so a second event claim is refused by name, and so the policy
-- page can say the claim was paid while the plan runs on to its maturity. Both null until then, or both set.
ALTER TABLE policy.education_terms
    ADD COLUMN event_date     DATE,
    ADD COLUMN event_claim_id UUID,
    ADD CONSTRAINT education_terms_event CHECK ((event_date IS NULL) = (event_claim_id IS NULL));

GRANT UPDATE ON policy.education_terms TO app_role;
```

- [ ] **Step 2: Failing test** in `EducationIssuanceIntegrationTest` (it already sells real education policies; add `db-migrations/policy/V47__education_event.sql` after V46):

```java
/** Step 3: the first settled event claim pays, premiums stop, the plan runs on, and a second event is refused. */
@Test
void theFirstClaimLeavesThePlanInForceStopsPremiumsAndIsTheOnlyOne() {
    UUID tenant = UUID.randomUUID();
    Sold sold = sell(tenant, DecisionOutcome.ACCEPT, null);       // death + critical illness, lump sum
    asTenant(tenant, () -> { policyApi.activateOnFirstPremium(sold.policyNumber()); return null; });
    UUID claimId = UUID.randomUUID();
    LocalDate died = LocalDate.now().minusDays(3);

    asTenant(tenant, () -> { policyApi.dischargeForSettledClaim(sold.policyNumber(), null, null, died, claimId,
        "claims:" + claimId); return null; });

    PolicyView policy = asTenant(tenant, () -> policyApi.getPolicy(sold.policyNumber()));
    assertThat(policy.status()).isEqualTo("ACTIVE");                     // not SURRENDERED
    PolicyEducationTermsView terms = asTenant(tenant, () -> policyApi.educationTerms(sold.policyNumber())).orElseThrow();
    assertThat(terms.eventDate()).isEqualTo(died);
    assertThat(terms.eventClaimId()).isEqualTo(claimId);
    assertThat(jdbc.queryForObject("SELECT count(*) FROM policy.coverage WHERE policy_number = ? AND active",
        Long.class, sold.policyNumber())).isZero();                      // death and CI both ended
    assertThat(events.stream(DomainEventEnvelope.class)
            .filter(e -> e.eventType().equals("policy.PremiumsEnded")))
        .singleElement()
        .satisfies(e -> assertThat(((Map<?, ?>) e.payload()).get("after")).isEqualTo(died.toString()));

    // A second event: refused by name, before any amount is worked out.
    assertThatThrownBy(() -> asTenant(tenant, () -> policyApi.claimableCover(sold.policyNumber(), null, null,
            LocalDate.now(), "CRITICAL_ILLNESS")))
        .isInstanceOf(InvalidPolicyStateException.class)
        .hasMessageContaining("already paid its one claim");

    // Redelivered settlement: nothing changes, no second event.
    asTenant(tenant, () -> { policyApi.dischargeForSettledClaim(sold.policyNumber(), null, null, died, claimId,
        "claims:" + claimId); return null; });
    assertThat(events.stream(DomainEventEnvelope.class)
        .filter(e -> e.eventType().equals("policy.PremiumsEnded")).count()).isEqualTo(1);
}
```

The class needs `@RecordApplicationEvents` and `@Autowired ApplicationEvents events` (copy the import style from `AgentQuotationFlowIntegrationTest`), and imports for `DomainEventEnvelope`, `InvalidPolicyStateException`, `Map`, `assertThatThrownBy`.

- [ ] **Step 3: Run it; expect FAIL** (status SURRENDERED today):
  `./mvnw -B -o -q test -Dtest='EducationIssuanceIntegrationTest#theFirstClaimLeavesThePlanInForceStopsPremiumsAndIsTheOnlyOne'`

- [ ] **Step 4: Implement.**

`Coverage.java`:
```java
/** Ends this cover (education formula cover, Step 3: a plan pays one event, so the others end with it). */
public void end() {
    this.active = false;
}
```

`PolicyEducationTermsView` gains trailing `LocalDate eventDate, UUID eventClaimId`; `PolicyEducationTerms` gains the two columns, `toView()` passes them, and:
```java
/** The one event this plan pays. Idempotent for the same claim; a different claim is refused by the caller. */
public boolean recordEvent(UUID claimId, LocalDate date) {
    if (claimId.equals(eventClaimId)) return false;
    this.eventClaimId = claimId;
    this.eventDate = date;
    return true;
}
public UUID getEventClaimId() { return eventClaimId; }
public LocalDate getEventDate() { return eventDate; }
```
The issuance call (`UnderwritingDecisionEventListener`) passes `null, null` for the two new trailing fields.

`EducationTerms.java`:
```java
/**
 * The plan's one insured event was paid (Step 3): record it, end every event cover -- death, disability and
 * critical illness -- and say whether premiums now stop (false on a redelivery of the same claim).
 */
boolean dischargeForEvent(String policyNumber, UUID claimId, LocalDate dateOfEvent) {
    PolicyEducationTerms row = terms.findById(policyNumber).orElseThrow(() -> new InvalidPolicyStateException(
        "Education policy " + policyNumber + " has no education terms, so its claim cannot be recorded"));
    if (row.getEventClaimId() != null && !row.getEventClaimId().equals(claimId)) {
        throw new InvalidPolicyStateException("Education policy " + policyNumber + " already paid its one claim ("
            + row.getEventClaimId() + ", on " + row.getEventDate() + "); claim " + claimId + " cannot be paid as well");
    }
    if (!row.recordEvent(claimId, dateOfEvent)) return false;
    terms.save(row);
    coverages.findByPolicyNumberAndActiveTrue(policyNumber).forEach(c -> { c.end(); coverages.save(c); });
    return true;
}

/** A second event claim is refused by name, before any amount is worked out. */
void refuseSecondEvent(String policyNumber) {
    terms.findById(policyNumber).filter(t -> t.getEventClaimId() != null).ifPresent(t -> {
        throw new InvalidPolicyStateException("This education plan already paid its one claim, for an event on "
            + t.getEventDate() + ": it pays once, and the education money is still paid at the end of the term");
    });
}
```

`PolicyApiImpl.dischargeForSettledClaim`, a new branch right after the funeral branch and before the scheme check:
```java
// AN EDUCATION PLAN IS NOT DISCHARGED BY ITS CLAIM (education formula cover, Step 3). The claim paid 75% of the
// target; premiums stop from the event, the other covers end (one event is ever paid), and the policy runs on so
// the education money is still paid at maturity. Closing it here would cancel that maturity.
if (productApi.resolveEducationBasis(policy.getProductVersionId()).education()) {
    if (educationTerms.dischargeForEvent(policyNumber, claimId, dateOfEvent)) {
        eventPublisher.publishEvent(DomainEventEnvelope.of("policy.PremiumsEnded", tenantId,
            Map.of("policyNumber", policyNumber, "after", dateOfEvent.toString(),
                   "reason", "The education plan's claim was paid for an event on " + dateOfEvent
                       + "; premiums stop and the education money is still paid at the end of the term")));
    }
    policyRepository.save(policy);
    return;
}
```

`PolicyApiImpl.claimableCover`, in the individual branch before the coverage lookup:
```java
if (productApi.resolveEducationBasis(policy.getProductVersionId()).education()) {
    educationTerms.refuseSecondEvent(policyNumber);
}
```

YAML `PolicyEducationTermsView`: add `eventDate: { type: [string, "null"], format: date }` and `eventClaimId: { type: [string, "null"], format: uuid }` (not required).

- [ ] **Step 5: Run** `EducationIssuanceIntegrationTest`, `PolicyContractTest`, `PolicyClaimClosureTest`, `PolicyApiIntegrationTest`, `TenantTableRlsCoverageIntegrationTest`. Expected: PASS. (`PolicyClaimClosureTest` proves non-education policies still close.)
- [ ] **Step 6: Commit** `feat(policy): an education plan pays one claim and runs on to its maturity (policy V47)`.

### Task 2: The maturity survives the death and is paid to the beneficiary (benefitpayout V7)

**Files:**
- Create: `backend/db-migrations/benefitpayout/V7__pays_beneficiary.sql`
- Modify: `benefitpayout/domain/PayoutInstalment.java`, `benefitpayout/domain/PremiumTally.java`, `benefitpayout/application/BenefitPayoutApiImpl.java`, `ClaimEventListener.java`, `PolicyEventListener.java`, `Views.java`, `benefitpayout/api/PayoutInstalmentView.java`, `api/openapi/openapi-benefitpayout.yaml`
- Test: create `backend/src/test/java/tz/co/nlolo/lifeplatform/policy/EducationPayoutIntegrationTest.java` (beside the issuance test, so it reuses `sell` via a copy of the fixture; migrations FuneralTestMigrations.ALL + product V36, underwriting V25, policy V46, V47, benefitpayout V7)

**Interfaces:**
- Consumes: `PolicyApi.educationTerms(policyNumber)` (gated on the version, Step 2), `policy.PremiumsEnded` from Task 1.
- Produces: `PayoutInstalmentView.paysBeneficiary` (boolean, trailing). `BenefitPayoutApiImpl.onDeathClaimApproved(String policyNumber, LocalDate dateOfDeath)`; `BenefitPayoutApiImpl.endPremiumsAfter(String policyNumber, LocalDate after)`.

- [ ] **Step 1: Migration.**

```sql
-- db-migrations/benefitpayout/V7__pays_beneficiary.sql
-- An education plan's maturity after the parent's death (education formula cover, Step 3, 2026-12-17): still owed,
-- and paid to the beneficiary named on the policy. The reviewer types the payee as for any payout; this flag tells them
-- whose number it is.
ALTER TABLE benefitpayout.payout_instalment
    ADD COLUMN pays_beneficiary BOOLEAN NOT NULL DEFAULT false;
```

- [ ] **Step 2: Failing tests** (`EducationPayoutIntegrationTest`):

```java
/** A death on an education plan cancels nothing it still owes: the maturity stays, for the beneficiary. */
@Test
void aDeathKeepsTheMaturityForTheBeneficiary() {
    UUID tenant = UUID.randomUUID();
    String policyNumber = sell(tenant);                                // education, lump sum, issued
    asTenant(tenant, () -> { benefitPayoutApi.onDeathClaimApproved(policyNumber, LocalDate.now()); return null; });
    PayoutInstalmentView maturity = maturityOf(tenant, policyNumber);
    assertThat(maturity.status()).isNotEqualTo(InstalmentStatus.CANCELLED);
    assertThat(maturity.paysBeneficiary()).isTrue();
    assertThat(maturity.proofOfLifeRequired()).isFalse();
}

/** Premiums ended at the event: the maturity is not held for premiums nobody owes. */
@Test
void premiumsEndingCutsTheTallyBack() {
    UUID tenant = UUID.randomUUID();
    String policyNumber = sell(tenant);
    LocalDate issued = asTenant(tenant, () -> policyApi.getPolicy(policyNumber)).issueDate();
    asTenant(tenant, () -> { benefitPayoutApi.endPremiumsAfter(policyNumber, issued); return null; });
    // No premium was due on or before the issue date, so the plan is paid up to any later payout.
    assertThat(jdbc.queryForObject("SELECT premium_paying_until FROM benefitpayout.premium_tally WHERE policy_number = ?",
        LocalDate.class, policyNumber)).isEqualTo(issued);
}

/** Any other policy's death still cancels what lay ahead (the existing rule, unchanged). */
@Test
void anotherPolicysDeathStillCancelsItsMaturity() { /* an endowment with a MATURITY payout row, via ProductApi
   (copy the term() fixture shape from AgentQuotationFlowIntegrationTest, adding the payout row as
   EducationTestFixtures does); onDeathClaimApproved -> the MATURITY instalment is CANCELLED */ }
```
Write the third test's body in full when implementing; it must publish a non-education version with one `PayoutRowInput(PayoutKind.MATURITY, ..., PERCENT_OF_SA, 100)` and a 60-month term, issue through `policyApi.issuePolicy`, then assert CANCELLED.

- [ ] **Step 3: Run; expect FAIL** (methods missing — compile error counts as the red).
- [ ] **Step 4: Implement.**

`PayoutInstalment`: column `pays_beneficiary`, getter, and
```java
/** This payout goes to the beneficiary named on the policy: the life it was for has died (Step 3). */
public void payBeneficiary() { this.paysBeneficiary = true; }
```
`PremiumTally`:
```java
/** No premium is owed after {@code after} (policy.PremiumsEnded): the paying end comes forward, never back. */
public void endPremiumsAfter(LocalDate after) {
    if (premiumPayingUntil == null || after.isBefore(premiumPayingUntil)) premiumPayingUntil = after;
}
```
`BenefitPayoutApiImpl`:
```java
/**
 * A death claim was approved. On an education plan (Step 3) the education money is still owed: its MATURITY stays and
 * is paid to the beneficiary, and only what else lay ahead is cancelled. Every other policy: cancelFuture, as before.
 */
@Transactional
public void onDeathClaimApproved(String policyNumber, LocalDate dateOfDeath) {
    PolicyView policy = policyApi.getPolicy(policyNumber);
    boolean education = productApi.resolveEducationBasis(policy.productVersionId()).education();
    if (!education) {
        cancelFuture(policyNumber, dateOfDeath, "Death claim approved");
        return;
    }
    for (PayoutInstalment i : instalments.findByPolicyNumberAndDueDateGreaterThanEqual(policyNumber, dateOfDeath)) {
        if (i.kind() == PayoutKind.MATURITY) {
            i.payBeneficiary();
            instalments.save(i);
        } else if (i.kind() != PayoutKind.ANNUITY && i.cancel("Death claim approved")) {
            instalments.save(i);
        }
    }
}

/** policy.PremiumsEnded: the tally stops counting premiums after {@code after}, and anything it held is released. */
@Transactional
public void endPremiumsAfter(String policyNumber, LocalDate after) {
    tallies.findById(policyNumber).ifPresent(tally -> {
        tally.endPremiumsAfter(after);
        tallies.save(tally);
        for (PayoutInstalment held : instalments.findByPolicyNumberAndStatus(policyNumber, InstalmentStatus.ON_HOLD.name())) {
            if (tally.isPaidUpTo(held.getDueDate()) && streamAllowsRelease(held)) {
                held.release();
                instalments.save(held);
            }
        }
    });
}
```
`ClaimEventListener`: replace the `cancelFuture` call with `api.onDeathClaimApproved(policyNumber, dateOfEvent)`.
`benefitpayout.PolicyEventListener`: add `'policy.PremiumsEnded'` to the condition and
```java
case "policy.PremiumsEnded" -> withTenant(envelope, p -> api.endPremiumsAfter(
    (String) p.get("policyNumber"), LocalDate.parse((String) p.get("after"))));
```
`PayoutInstalmentView` gains trailing `boolean paysBeneficiary`; `Views.of` passes `i.isPaysBeneficiary()`; YAML `PayoutInstalmentView` adds `paysBeneficiary: { type: boolean }` (required, since it always has a value — add it to the schema's `required` list if the schema has one).

- [ ] **Step 5: Run** `EducationPayoutIntegrationTest`, `EducationIssuanceIntegrationTest`, `BenefitPayoutApiIntegrationTest`, `PayoutLifecycleIntegrationTest`, `BenefitPayoutContractTest`, `FreeLookIntegrationTest`, `TenantTableRlsCoverageIntegrationTest`, `ModularityTests`. Add benefitpayout V7 to any of these whose list stops at V6 and reads `payout_instalment` through JPA (every class that applies benefitpayout V1 needs V7 now, because the entity maps the column): grep `db-migrations/benefitpayout/V6__acted_alone.sql` across `src/test` and add V7 after it in each hand-listed class; if `FuneralTestMigrations`/`AnnuityTestMigrations` list V6, add V7 there — this is the one case the shared list must change, because the entity change applies to every class.
- [ ] **Step 6: Commit** `feat(benefitpayout): an education plan's maturity survives the death and is paid to the beneficiary (benefitpayout V7)`.

### Task 3: Dev database and a live check

- [ ] Apply V47 and V7 to the dev DB (psql as in Global Constraints), restart the backend.
- [ ] Extend `backend/scripts/bumaco-education-demo.sh` only if a claim can be settled through REST on the dev stack without the payment rail; otherwise record in the plan's as-built notes that the end-to-end claim run is Step 4's live run (approved plan: "Live run after Step 4").

---

## Part B — the screens (impeccable skill)

### Task 4: Who to pay, and that the claim was paid

**Files:** modify `frontend/src/features/payouts/PayoutPage.tsx`, `frontend/src/features/policies/EducationTermsPanel.tsx` (+ its test); run `npm run generate:api`.

- [ ] **Payout page:** when `instalment.paysBeneficiary`, show above the review form, in the page's existing note style: "The parent has died: pay this to the beneficiary named on the policy." with a link to the policy's Beneficiaries tab (`/staff/policies/{policyNumber}?tab=beneficiaries` — check the policy page's tab query name before writing it).
- [ ] **Education plan card:** when `terms.eventDate`, add a `Field` "Claim paid" → "For an event on {date}: premiums stopped, and the education money is still paid at the end of the term". Test: renders when present, absent otherwise.
- [ ] Tests: `EducationTermsPanel.test.tsx` (extend), and a `PayoutPage` test if the file has one; otherwise test the note through `PayoutsPanel.test.tsx`'s fixture style.
- [ ] Run vitest on `src/features/payouts` and `src/features/policies`; `npx tsc --noEmit`; eslint on the changed files. Build the preview and look at both screens at 150%.
- [ ] Commit `feat(console): the payout says to pay the beneficiary; the education card says the claim was paid`.

### Task 5: Step close

- [ ] Solo review of `git diff education-formula-step2...education-formula-step3`: the seams — discharge ↔ billing (`endBillingAfter`) ↔ payout tally ↔ maturity; a redelivered settlement; a non-education death unchanged.
- [ ] Update the as-built notes below and the project memory. No merge, no full checks (user).

---

## Known limits (raise with the user, not blocking)

- The "one event" record is written at SETTLEMENT. A second claim registered while the first is approved but not yet paid is not refused by this rule; it would fail at its own settlement (`dischargeForEvent` refuses a different claim, raising the existing POLICY_CLOSURE_FAILED alert). Refusing it earlier needs claims to ask policy about open claims — out of scope.
- A disability or critical-illness claim pays the parent; the maturity still goes to the parent (only a DEATH marks it for the beneficiary).
- After the event the plan cannot lapse (review finding 1 adds the exemption); the maturity is paid regardless.
- The IFRS 17 engine extract keeps projecting the original premium and death cover after the event (the funeral FREE_COVER gap); reinsurance's cover period stays open to maturity.
- Notices after a death still address the policyholder (the parent).

## Plan review (2026-12-17): one reviewer against the code at b2732791; each finding re-checked before folding in

These override the tasks above where they differ.

1. **Blocker — a pre-event arrear can still lapse the plan and cancel the maturity.** `endBillingAfter` waives only invoices due strictly after `after` (BillingApiImpl:1245). An unpaid invoice due on or before the event stays open, escalates, and `billing.PolicyLapseRecommended` → `PolicyLapseRecommendedEventListener` → `lapsePolicy` → benefitpayout `cancelFuture`. **Task 1 adds:** in `PolicyLapseRecommendedEventListener`, beside the credit-life and account exemptions, do not lapse an education policy whose event is recorded (log why). **Pre-event arrears — user decision 2026-12-17: WAIVE them** with the later premiums, so the education money is paid in full. Built as a `waiveArrears: true` key on the education `policy.PremiumsEnded` payload: billing's `endBillingAfter` then also waives UNSETTLED invoices due on or before `after` (paid ones untouched); benefitpayout's `endPremiumsAfter(after, true)` treats every premium due up to the paying end as settled (`paidToDate` moves up to it), so the maturity is never held. Reinsurance ignores the key (its ceded premium stops at `after`, as now). The funeral FREE_COVER payload carries no key, so nothing changes for it. Task 1 tests an unpaid pre-event invoice ends WAIVED and the arrears case stops escalating.
2. Task 1 test: `PolicyView.status()` is the `PolicyStatus` enum — compare with `PolicyStatus.ACTIVE`.
3. **The paid claim's own cover read** (`GET /claims/{id}/claimable-cover`, used by the assessment and settlement panels) calls `policyApi.claimableCover` after settlement too. **Change:** in the education branch of `claimableCover`, once the event is recorded: a request dated the event date is valued from that benefit's row including ended rows (add `CoverageRepository.findByPolicyNumberAndBenefitType`); any other date is refused by `refuseSecondEvent`. A second claim dated the same day still fails at its settlement (`dischargeForEvent` refuses a different claim).
4. Task 2: REST returns `benefitpayout/infrastructure/PayoutInstalmentResponse.java` — add `paysBeneficiary` there too. The YAML schema is `PayoutInstalment` (openapi-benefitpayout.yaml:521), with a `required` list.
5. Task 2 migrations: 72 test classes hand-list `benefitpayout/V6`; the shared chain is FuneralTestMigrations ⊃ AnnuityTestMigrations ⊃ DepositTestMigrations (V1–V4, V6 at lines 57–60). **Change:** write V7 re-runnable (`ALTER TABLE IF EXISTS … ADD COLUMN IF NOT EXISTS`, as V6 does); add it once to `DepositTestMigrations` after V6 and after V6 in each hand-listed class; do NOT list it again in the new test class. Make V47 re-runnable too (`ADD COLUMN IF NOT EXISTS`, `DROP CONSTRAINT IF EXISTS` before `ADD CONSTRAINT`).
6. Task 2 tests autowire `BenefitPayoutApiImpl` (the new methods are not on the interface).
7. Note: `ClaimInvestmentComponent` books cash value as a claim's investment component; an education version carries no cash-value plan (Step 1 clears it), so it books zero. Assert it in Task 1's test. The IFRS 17 engine extract (`EnginePolicySnapshots`) has no `PremiumsEnded` mapping — the same gap funeral FREE_COVER already has; listed under Known limits.
8. Note: reinsurance stops ceded premium on `PremiumsEnded`; the cover period stays open to maturity. Known limits.
9. Edge: a death claim on a plan that lapsed after the death — the lapse already cancelled the maturity. Claims' on-risk check uses the date of death; record in Known limits, no change in this step.
10. Step 4 note: `onDeathClaimApproved` keeps only MATURITY rows; Step 4's instalment rows must also survive a death and owe no proof of life.
11. After the event, check during Task 1 whether an education policy can be made paid-up, surrendered or loaned against (Step 1 cleared cash-value terms, so likely refused already); if any is offered, refuse it once the event is recorded.

## As built (2026-12-17)

- b758509e (Task 1): policy V47; education branch in `dischargeForSettledClaim` (publishes `PremiumsEnded` with `waiveArrears: true`); `claimableCover` lets the paid claim read its own cover by date of event and refuses any other; lapse exemption. Billing: `endBillingAfter(..., waiveArrears)` and — found while verifying — a waived invoice's arrears case now RESOLVES (a hand waiver already did this; the premiums-ended waiver did not, so reminders and a lapse recommendation would have continued). The test proves the year of invoices billed ahead is waived, including the arrear due on the event day.
- 3f41f53c (Task 2): benefitpayout V7 (`pays_beneficiary`, re-runnable), added after V6 in all 74 test migration lists; `onDeathClaimApproved`, `endPremiumsAfter(after, arrearsWaived)`; `PremiumsEnded` heard by benefitpayout.
- f28ac1a3 (Task 4): payout page note + no pre-filled number for a beneficiary payout; Education plan card "Claim paid". vite.config `strictExecutionOrder: true`: the built console went blank again after these imports (the React chunk alone did not hold).
- Task 3: V47 and V7 applied to the dev DB; backend restarted. No REST claim was settled live (the payment rail is in the way); the end-to-end claim run is Step 4's live run, as the approved plan says.
- Tests run (affected classes only, per the user): EducationIssuanceIntegrationTest 6, PolicyClaimClosureTest 14, PolicyContractTest 61, MainMemberDeathIntegrationTest 4, AccountPolicyLifecycleIntegrationTest 6, PayoutLifecycleIntegrationTest 8, BenefitPayoutApiIntegrationTest 2, BenefitPayoutContractTest 10, ClaimSettlementEndToEndTest 13, FreeLookIntegrationTest 6, BillingApiIntegrationTest 53, TenantTableRlsCoverageIntegrationTest, ModularityTests — all pass. Vitest payouts + policies 290 pass (35 files) after the PayoutPage test's loan mock.
- Not seen live: the payout page note (it shows only on a DUE beneficiary maturity, which falls due in 2031 on the dev data); covered by `PayoutPage.test.tsx`.

## Self-review

- Approved plan Step 3: first settled DEATH/PTD/CI ends the other covers (Task 1), publishes PremiumsEnded (Task 1), does not close (Task 1); ClaimEventListener keeps maturity and flags the beneficiary (Task 2); maturity needs no proof of life (verified, asserted in Task 2); `claimableCover` refuses a second event by name (Task 1). Added: the tally seam (Task 2), found while verifying.
- Names: `dischargeForEvent`, `refuseSecondEvent`, `recordEvent`, `end()`, `payBeneficiary()`, `paysBeneficiary`, `onDeathClaimApproved`, `endPremiumsAfter`, `eventDate`, `eventClaimId` — used consistently.
- Placeholders: Task 2's third test is described with its exact fixture and assertion; write it out when implementing.
