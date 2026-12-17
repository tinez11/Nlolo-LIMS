# Education Formula Cover — Step 2: Choices on the Quote, the Case and the Policy — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task (the user's standing preference is direct implementation, not subagents). Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An education-formula product can be quoted with every per-policy option, proposed, underwritten and issued. The policy is priced by `ProductApi.quoteEducation`, never by a per-mille rate, and keeps the customer's choices and the priced figures for life.

**Architecture:** The customer's options travel as one `EducationChoice` record (underwriting api):
- It is stored per case in `underwriting.education_choice` (V25), copying `UnitLinkedChoices`.
- It is carried from an accepted agent quotation into the case it opens.
- It is checked again at acceptance.
- At issuance, `UnderwritingDecisionEventListener` gains an education branch: price with `quoteEducation`, apply the underwriter's loading, issue at the quote's target, then call `PolicyApi.recordEducationTerms`. That writes `policy.education_terms` (V46) and ends the cover rows for riders the customer did not choose.
- benefitpayout dates the MATURITY row at the policy's education maturity fund, so inflation protection pays what was priced.
- The term and premium frequency are the case's own (`requestedTermMonths`, `premiumFrequency`), not repeated in the choice. The sale channel is the case's `salesChannel`.

**Tech Stack:** Java 21, Spring Boot, JPA, Postgres 16 (Testcontainers), JUnit 5 + AssertJ; React + TypeScript + react-hook-form + zod, Vitest.

**Approved plan:** `C:\Users\USER\.claude\plans\mossy-soaring-wave.md`, Step 2. **Step 1:** merged 503a7069 (`2026-12-17-education-formula-step1-pricing.md`).

## Global Constraints

- **Every option is chosen per policy:** PTD, CI, inflation %, lump sum or instalments (years + frequency), and Target or Budget mode (user, 2026-12-17). Each one is offered only when the version offers it (`EducationBasis.offers*`).
- **One computation:** every premium, target and instalment comes from `ProductApi.quoteEducation`. Nothing re-derives a figure.
- **Commission basis = "will an agent earn commission on this policy"** (plan review, 2026-12-17). This resolves the agent exactly as issuance does (`PolicyApiImpl.agentOfRecordFor`): the client's registering agent first (`partyApi.getPartyDetail(applicant).registeredByPartyId()` → `distributionApi.agentIdForParty`), then the case's agent of record. If either exists the channel is `Channel.AGENT`; otherwise `Channel.DIRECT`. A BROKER or BANCASSURANCE case with an agent is AGENT.
  - **Why:** an agent's saved quotation opens its case with no agent of record (`AgentQuotationController.submit` passes null), so the case is filed DIRECT. The policy still pays the registering agent commission. Pricing on the case's `salesChannel` would charge the direct-sale premium on a commissioned sale.
  - Lives in one package-private helper, `EducationChoices.channelOf(case)`, used by record, decision and the case quote.
  - The agent quotation (`QuotationDocuments.price`) prices AGENT: the client is the agent's own (`requireOwnClient`), or a prospect that agent will register.
- **The case's sum assured is the education target the choice prices:** `quote.originalSumAssured()`. In Budget mode the caller opens the case at the target the quote solved. Recording a choice that prices a different target is refused, naming both figures (the `UnitLinkedChoices` rule).
- **Underwriting loading still applies** on top of the formula premium (approved plan). LOADED is allowed.
- **Term in whole years:** the case's `requestedTermMonths` must be a multiple of 12. Frequency must be MONTHLY, QUARTERLY or ANNUALLY.
- **After the parent's death** the money goes to the named beneficiary. That is Step 3; this step only issues.
- The quotation **PDF** for an education product is Step 5. Until then `QuotationDocuments.quotation` refuses it by name. `price` (the saved agent quotation) works.
- The **public quote link and customer portal** are left out (Step 2c, its own plan). Their quote flows keep refusing education-formula products.
- Commit explicit paths only (`git commit -- <paths>`). Maven runs on the host (`JAVA_HOME=~/.jdks/jdk-21.0.12.1+1 ./mvnw -o -q test -Dtest=…`), one heavy run at a time. Vitest runs from PowerShell with an uppercase `C:`. Never run Prettier.
- All frontend work goes through the impeccable skill and follows DESIGN.md: existing `Section`, `FormField`, `CheckboxField` and panel patterns, plain-language copy, no new fonts or colours. A UI change can break e2e tests that rely on screen names, so check `frontend/e2e` in the same task.
- Branch: `education-formula-step2` off `main`.

---

## File Structure

| File | Responsibility |
|---|---|
| `underwriting/api/EducationChoice.java` (create) | The customer's options, minus term, frequency and channel |
| `db-migrations/underwriting/V25__education_choice.sql` (create) | One row per case; CHECKs; RLS; grant |
| `underwriting/domain/EducationChoiceEntity.java` (create) | JPA row |
| `underwriting/infrastructure/EducationChoiceRepository.java` (create) | Spring Data |
| `underwriting/application/EducationChoices.java` (create) | record / read / price / checkDecision, the version's rules via `quoteEducation` |
| `underwriting/application/UnderwritingApiImpl.java` (modify) | Remove the Step 1 sales guard; wire choices; decision check |
| `underwriting/api/UnderwritingApi.java` (modify) | `recordEducationChoice`, `educationChoice`, `educationQuote` |
| `underwriting/infrastructure/UnderwritingController.java`, `OpenCaseRequest.java`, `EducationChoiceNotFoundException.java`, `UnderwritingExceptionHandler.java` (modify/create) | GET/PUT `/underwriting/cases/{id}/education-choice`; `education` on open-case |
| `backend/api/openapi/openapi-underwriting.yaml` (modify) | Contract |
| `omnichannel/infrastructure/QuotationDocumentController.java`, `AgentQuotationController.java` (modify) | `education` on the quotation body; recorded on the case at proposal |
| `omnichannel/application/QuotationDocuments.java` (modify) | `price` for an education version; `quotation` refuses it until Step 5 |
| `db-migrations/policy/V46__education_terms.sql` (create) | The policy's choices + priced figures |
| `policy/domain/PolicyEducationTerms.java`, `policy/infrastructure/PolicyEducationTermsRepository.java` (create) | JPA row + repo |
| `policy/api/PolicyApi.java`, `policy/api/PolicyEducationTermsView.java` (modify/create) | `recordEducationTerms`, `educationTerms` |
| `policy/application/PolicyApiImpl.java` (modify) | Store terms; end unchosen rider covers |
| `policy/application/UnderwritingDecisionEventListener.java` (modify) | The education issuance branch |
| `policy/infrastructure/PolicyController.java` + `openapi-policy.yaml` (modify) | GET `/policies/{n}/education-terms` |
| `benefitpayout/application/BenefitPayoutApiImpl.java` (modify) | MATURITY amount = education maturity fund |
| `frontend/src/api/education.ts` (create) | Client for quote, choice and policy terms |
| `frontend/src/features/underwriting/EducationChoiceFields.tsx` (+ test) (create) | The options plus live figures, shared by calculator, open-case and case page |
| `frontend/src/features/underwriting/QuotationCalculatorPage.tsx`, `QuotationPreview.tsx`, `OpenUnderwritingCasePage.tsx`, `UnderwritingCaseDetailPage.tsx` (modify) | Wiring |
| `frontend/src/features/policies/PolicyDetailPage.tsx` (+ `EducationTermsPanel.tsx`) (modify/create) | The policy's education terms |
| `backend/scripts/bumaco-education-demo.sh` (modify) | Extended to propose, accept and issue, then check the policy premium |

---

## Part A — backend (Tasks 1–5)

### Task 1: The choice on the case (underwriting V25)

**Files:** create `EducationChoice.java`, `V25__education_choice.sql`, `EducationChoiceEntity.java`, `EducationChoiceRepository.java`, `EducationChoices.java`; modify `UnderwritingApi.java`, `UnderwritingApiImpl.java`; test `UnderwritingApiIntegrationTest.java`.

**Interfaces:**
- Consumes (Step 1): `ProductApi.quoteEducation(UUID versionId, EducationQuoteInput input, int ageAtEntry)` → `EducationQuote`; `ProductApi.resolveEducationBasis(UUID)` → `EducationBasis`; `EducationQuoteRefusedException`.
- Produces:
  ```java
  package tz.co.nlolo.lifeplatform.underwriting.api;
  public record EducationChoice(EducationQuoteInput.Mode mode, BigDecimal amount, boolean ptd, boolean ci,
                                BigDecimal inflationPercent, EducationQuoteInput.Payout payout,
                                Integer instalmentYears, PayoutFrequency instalmentFrequency) {}
  // UnderwritingApi
  EducationChoice recordEducationChoice(UUID caseId, EducationChoice choice, String recordedBy);
  Optional<EducationChoice> educationChoice(UUID caseId);        // empty for any other case, never throws
  Optional<EducationQuote> educationQuote(UUID caseId);          // the choice priced today; empty if none
  ```

- [ ] **Step 1: Migration.**
  ```sql
  -- db-migrations/underwriting/V25__education_choice.sql
  -- An education-formula case's options (education formula, Step 2, 2026-12-17). The term, frequency and sale channel
  -- are the case's own and are not repeated here.
  CREATE TABLE underwriting.education_choice (
      case_id               UUID PRIMARY KEY REFERENCES underwriting.underwriting_case (case_id),
      tenant_id             UUID NOT NULL,
      mode                  VARCHAR(10) NOT NULL CHECK (mode IN ('TARGET','BUDGET')),
      amount                NUMERIC(19,2) NOT NULL CHECK (amount > 0),
      ptd                   BOOLEAN NOT NULL,
      ci                    BOOLEAN NOT NULL,
      inflation_percent     NUMERIC(7,4) NOT NULL DEFAULT 0 CHECK (inflation_percent >= 0 AND inflation_percent <= 20),
      payout                VARCHAR(12) NOT NULL CHECK (payout IN ('LUMP_SUM','INSTALMENTS')),
      instalment_years      INTEGER CHECK (instalment_years >= 1),   -- the pricer bounds years x frequency (<= 120 instalments)
      instalment_frequency  VARCHAR(12) CHECK (instalment_frequency IN ('ANNUAL','SEMI_ANNUAL','QUARTERLY','MONTHLY')),
      recorded_by           VARCHAR(255) NOT NULL,
      recorded_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
      CONSTRAINT education_choice_instalments CHECK (
          (payout = 'INSTALMENTS') = (instalment_years IS NOT NULL AND instalment_frequency IS NOT NULL))
  );
  ALTER TABLE underwriting.education_choice ENABLE ROW LEVEL SECURITY;
  CREATE POLICY education_choice_tenant_isolation ON underwriting.education_choice
      USING (tenant_id = NULLIF(current_setting('app.current_tenant_id', true), '')::uuid);
  GRANT SELECT, INSERT, UPDATE ON underwriting.education_choice TO app_role;
  ```
  Check the instalment bounds against `EducationPricer.MAX_INSTALMENTS` and the pricer's year limit before writing. Match whatever the pricer allows.
- [ ] **Step 2: Failing tests** in `UnderwritingApiIntegrationTest`. Add V25 to its migration list and replace `aCaseOnAnEducationFormulaProductIsRefusedUntilItsCalculatorIsReady` with:
  - `aFormulaCaseRecordsItsChoiceAndPricesTheWorkbookSample`: publish the sample (copy `ProductApiIntegrationTest.publishEducation`). Open a case at 100,000,000, MONTHLY, 60 months, applicant born 30 years ago, with an agent. Record `TARGET 100000000, no riders, INSTALMENTS 4 ANNUAL`. Then `educationQuote(caseId).premium()` = 1496276.53.
  - `aBudgetChoiceMustOpenTheCaseAtTheTargetItSolves`: a case at 50,000,000 with `BUDGET 1496276.53` is refused, and the message names 100,000,000.00 and 50,000,000.00.
  - `aChoiceNeedsWholeYearsAndAFormulaFrequency`: term 66 months is refused ("whole years"); SINGLE is refused (the pricer's message).
  - `aRiderTheProductDoesNotOfferIsRefused`: publish with `offersCi=false`, choose CI, and the pricer's message comes back.
  - `acceptanceNeedsAChoiceThatStillPrices`: ACCEPT with no choice is refused ("must record its education choice"). LOADED with a choice is accepted.
  - `anotherProductsCaseHasNoChoice`: `educationChoice` on an endowment case is empty, and `recordEducationChoice` there is refused ("Only an education-formula case").
- [ ] **Step 3: Run them and see them fail.** Command: `-Dtest=UnderwritingApiIntegrationTest#aFormula*+aBudget*+aChoice*+aRider*+acceptance*+another*`.
- [ ] **Step 4: Implement `EducationChoices`** (package-private `@Component`, the `UnitLinkedChoices` shape):
  ```java
  boolean isEducation(UnderwritingCase c) {
      EducationBasis b = productApi.resolveEducationBasis(c.getProductVersionId());
      return b != null && b.education();                 // null-safe: Mockito ProductApi in unit tests
  }
  EducationQuote price(UnderwritingCase c, EducationChoice choice) {
      Integer months = c.getRequestedTermMonths();
      if (months == null || months % 12 != 0) throw new UnderwritingValidationException(
          "An education plan runs whole years: give the term as 12, 24 … 240 months, not " + (months == null ? "nothing" : months));
      PremiumFrequency frequency = c.getPremiumFrequency() == null ? null : PremiumFrequency.valueOf(c.getPremiumFrequency());
      EducationQuoteInput in = new EducationQuoteInput(choice.mode(), choice.amount(), months / 12, frequency,
          channelOf(c), choice.ptd(), choice.ci(), choice.inflationPercent(), choice.payout(),
          choice.instalmentYears(), choice.instalmentFrequency());
      try {
          return productApi.quoteEducation(c.getProductVersionId(), in, ageAtEntry(c));
      } catch (EducationQuoteRefusedException e) {
          throw new UnderwritingValidationException(e.getMessage());   // the pricer's own words
      }
  }
  /** Whether an agent will earn commission on the policy -- issuance's own resolution (PolicyApiImpl.agentOfRecordFor). */
  EducationQuoteInput.Channel channelOf(UnderwritingCase c) {
      UUID registeredBy = partyApi.getPartyDetail(c.getApplicantPartyId()).registeredByPartyId();
      boolean agent = (registeredBy != null && distributionApi.agentIdForParty(registeredBy).isPresent())
          || c.getAgentOfRecordId() != null;
      return agent ? Channel.AGENT : Channel.DIRECT;
  }
  ```
  - `ageAtEntry`: the life assured (or the applicant) via `partyApi.getPartyDetail(...).dateOfBirth()`, in whole years at `proposedCommencementDate` or the Africa/Dar_es_Salaam date. No date of birth → "The parent's date of birth is needed to price an education plan". Check how `UnderwritingApiImpl` already reaches `PartyApi` and use the same field.
  - **Paying term:** the formula prices premiums over the whole term. A case whose `premiumPayingTermMonths` is neither null nor equal to `requestedTermMonths` is refused: "An education plan is paid for its whole term". Issuance passes null.
  - **Normalise before saving:** for LUMP_SUM, set years and frequency to null; a null inflation becomes 0. The V25 CHECKs then always hold.
  - `record`: price it, then require `case.sumAssured == quote.originalSumAssured()`. The message: `"The education target on this case is " + money(case) + " " + cur + ", but the choice prices " + money(quote) + "; open the case at the target"`. Upsert the entity.
  - `read`, and `checkDecision(case, outcome)`: on ACCEPT or LOADED, require a choice, price it, **and re-check the target rule**. The agent link or the parent's age may have changed since recording, and issuance issues at `quote.originalSumAssured()`.
  - One private method, `requireTarget(case, quote)`, serves record, decision and amendment.
  - Getter names on `UnderwritingCase` (`getRequestedTermMonths`, `getPremiumFrequency`, `getSalesChannel`, `getAgentOfRecordId`, `getProposedCommencementDate`, life assured) must be checked against the entity before writing.
- [ ] **Step 5: Wire `UnderwritingApiImpl`.**
  - **First**, close the customer portal: `CustomerProducts.apply` (omnichannel, ~line 298) sends an EDUCATION product down the adviser path and would open a case with no choice. Add an explicit refusal there, tested in that class's integration test: "This education plan is sold through an agent or the office for now". Grep for every other caller of `underwritingApi.openCase` (`grep -rn "underwritingApi.openCase\|\.openCase(" src/main/java`); any that is not the staff open-case endpoint or the agent quotation refuses an education product the same way.
  - **Then** delete `refuseAnEducationFormulaCase` and its calls. The group `openCase` already refuses any category but GROUP_LIFE or FUNERAL, so it needs nothing more.
  - Add the three API methods, copying `recordUnitLinkedChoice` and `unitLinkedChoice`: refuse on a decided case; empty for other products.
  - In the decision path, next to the unit-linked check: `if (!annuity && educationChoices.isEducation(c)) educationChoices.checkDecision(c, decision.outcome());`
  - **Amendment:** `ProposalAmendments.amendTerms` rewrites the sum assured, term, paying term, frequency and commencement together.
    - Inject `EducationChoices`; it is in the same package.
    - After `c.amendTerms(...)` and before the save, re-price the stored choice with `requireTarget`, and apply the paying-term rule.
    - Anything the choice can no longer price is refused: "This change does not fit the education choice: …". The funeral rule at lines 156–160 is the precedent.
    - Test in `ProposalAmendmentIntegrationTest` (add V36, V25).
- [ ] **Step 6: Run the new tests plus the whole `UnderwritingApiIntegrationTest`.** Expected: PASS. Also run `TenantTableRlsCoverageIntegrationTest`, which proves the new table has RLS.
- [ ] **Step 7: Commit** with explicit paths: `feat(underwriting): an education-formula case records its options and is priced by the formula`.

### Task 2: HTTP for the choice, and the agent quotation carries it

**Files:** modify `UnderwritingController.java`, `OpenCaseRequest.java`, `UnderwritingExceptionHandler.java`, `openapi-underwriting.yaml`, `QuotationDocumentController.java`, `QuotationDocuments.java`, `AgentQuotationController.java`; create `EducationChoiceNotFoundException.java`; tests `UnderwritingContractTest` (find its real name), `AgentQuotationControllerTest` / its integration test (find the class that covers `/agent-quotations`).

**Interfaces:**
- `GET /underwriting/cases/{caseId}/education-choice` → `EducationChoice`, or 404 `EDUCATION_CHOICE_NOT_FOUND`.
- `PUT /underwriting/cases/{caseId}/education-choice` (body `EducationChoice`) → `EducationChoice`. Same roles as the unit-linked choice endpoint.
- `GET /underwriting/cases/{caseId}/education-quote` → `EducationQuote` (the choice priced today), or 404.
- `OpenCaseRequest.education` (optional `EducationChoice`) is recorded right after the case opens, in the same transaction, as `unitLinked` is.
- `QuotationDocumentController.Body` gains a trailing `EducationChoice education`. `QuotationDocuments.Request` gains the same, with the existing short constructors passing null.

- [ ] **Step 1: Failing contract tests.**
  - Open a case with `education`, then GET the choice.
  - PUT a choice whose target disagrees → 422 with the message.
  - GET on an endowment case → 404.
  - GET the education quote → premium 1496276.53.
  All validated against the YAML. Remember from Step 1: optional blocks are a plain `$ref`, never `oneOf` with null.
- [ ] **Step 2: Failing quotation tests.**
  - `price` on an education version returns `Priced(quote = EducationQuote, sumAssured = originalSumAssured)`. In Budget mode, `sumAssured` is the solved target.
  - `POST /agent-quotations/{id}/proposal` opens the case at the solved target, records the choice and leaves a case whose `educationQuote` premium equals the saved quote's.
  - `quotation` (PDF) refuses: "The education quotation document is coming; quote it on screen for now". Check how a refused PDF is reported today (`CustomerRequestRefusedException`).
- [ ] **Step 3: Implement.**
  - In `QuotationDocuments.price` and `quotation`, check `productApi.resolveEducationBasis(in.productVersionId()).education()` **before** the portfolio switch. An education product's portfolio is END, which is in `PREMIUM_RATED`, so it would otherwise fall into the per-mille `premiumQuote` and demand the parent's sex.
  - The `education` field on the quotation body goes into `openapi-omnichannel.yaml` (`QuotationRequest`, also used for `AgentQuotation.inputs`), then run `npm run generate:api`.
  - Tests: `UnderwritingContractTest` and `AgentQuotationFlowIntegrationTest`. Add V36 and V25 to each class's own list, not to the shared `FuneralTestMigrations.ALL`, which 23 classes use.
  - Price with: age from the prospect's or applicant's date of birth at `asOf`; term from `policyTermMonths`, required to be whole years; frequency from the body; channel AGENT (the agent quotation is an agent sale).
  - In `AgentQuotationController.submit`, after `openCase`, call `underwritingApi.recordEducationChoice(opened.caseId(), inputs.education(), jwt.getSubject())` when `inputs.education() != null`.
- [ ] **Step 4: Run the contract and quotation tests.** Expected: PASS.
- [ ] **Step 5: Commit:** `feat(underwriting): education choice over HTTP; an agent's education quotation becomes its proposal`.

### Task 3: The policy keeps the terms (policy V46), and issuance prices by the formula

**Files:** create `V46__education_terms.sql`, `PolicyEducationTerms.java`, `PolicyEducationTermsRepository.java`, `PolicyEducationTermsView.java`; modify `PolicyApi.java`, `PolicyApiImpl.java`, `UnderwritingDecisionEventListener.java`, `PolicyController.java`, `openapi-policy.yaml`; tests: `PolicyApiIntegrationTest` (it drives the listener; add V36, V25, V46), plus `PolicyContractTest`.

**Interfaces:**
```java
public record PolicyEducationTermsView(String policyNumber, String mode, BigDecimal amount, boolean ptd, boolean ci,
    BigDecimal inflationPercent, String payout, Integer instalmentYears, String instalmentFrequency, String channel,
    BigDecimal originalSumAssured, BigDecimal maturityFund, BigDecimal immediateBenefit,
    BigDecimal instalmentAmount, int instalmentCount, BigDecimal formulaPremium) {}
// PolicyApi
void recordEducationTerms(String policyNumber, PolicyEducationTermsView terms, String recordedBy);
Optional<PolicyEducationTermsView> educationTerms(String policyNumber);
```
`formulaPremium` is the premium before loading. The policy's own premium is after it.

- [ ] **Step 1: Migration** `policy.education_terms`: `policy_number` PK referencing the policy table (check its real name and key in `policy/V1`); the columns above; CHECKs as in V25; RLS; `GRANT SELECT, INSERT`.
- [ ] **Step 2: Failing issuance test:** sample product, case as in Task 1 Step 2, choice `TARGET 100000000, CI yes, PTD no, LUMP_SUM`, ACCEPT. Then:
  - the policy premium = `quoteEducation(...).premium()` for that choice;
  - the policy sum assured is 100,000,000;
  - the term is 60 months;
  - `educationTerms` is present, with maturityFund 100,000,000 and channel AGENT;
  - the active covers are DEATH 75,000,000 and CRITICAL_ILLNESS 75,000,000, with no DISABILITY.
  A second test: LOADED +50% → premium = formula premium × 1.5, rounded HALF_UP to 2 dp. Check how the rated path rounds (`loadingMultiplier` at 6 dp) and do the same.
- [ ] **Step 3: Run it and see it fail.** Today the formula product falls through to the per-mille formula.
- [ ] **Step 4: Implement the listener branch.** Place it before the deferred-annuity branch, beside unit-linked:
  ```java
  if (productApi.resolveEducationBasis(decidedCase.productVersionId()).education()) {
      EducationQuote quote = underwritingApi.educationQuote(caseId).orElseThrow(() -> new IllegalStateException(
          "Education case " + caseId + " was accepted with no education choice"));
      EducationChoice choice = underwritingApi.educationChoice(caseId).orElseThrow();
      BigDecimal loading = decidedCase.decisionLoadingPercent() == null ? BigDecimal.ZERO : decidedCase.decisionLoadingPercent();
      BigDecimal premium = quote.premium().multiply(BigDecimal.ONE.add(loading.movePointLeft(2))).setScale(2, RoundingMode.HALF_UP);
      PolicyView issued = policyApi.issuePolicy(caseId, new PolicyApi.IssueRequest(
          decidedCase.applicantPartyId(), decidedCase.productId(), decidedCase.productVersionId(),
          quote.originalSumAssured(), decidedCase.sumAssuredCurrency(), premium, decidedCase.sumAssuredCurrency(),
          decidedCase.premiumFrequency(), decidedCase.agentOfRecordId(), nominationsAsBeneficiaries(decidedCase),
          "Automatic issuance on underwriting decision " + outcome, decidedCase.proposedCommencementDate(),
          decidedCase.requestedTermMonths(), null /* paid for the whole term: the formula priced it so */,
          decidedCase.lifeAssuredPartyId(),
          null), "system:underwriting-decision-listener");
      policyApi.recordEducationTerms(issued.policyNumber(), termsOf(issued.policyNumber(), choice, quote, decidedCase),
          "system:underwriting-decision-listener");
      return;
  }
  ```
  - `issuePolicy` returns `PolicyView` (verified). The 16-argument `IssueRequest` with a trailing null is the funeral and unit-linked shape.
  - Only the underwriter's loading applies. The rated path's rating multiplier does not: an education version carries an empty rating table, and its price is the formula's alone. This is intended.
  - `termsOf` needs the channel the case was priced on. Add `Optional<EducationQuoteInput.Channel> educationChannel(UUID caseId)` to `UnderwritingApi`, which delegates to `EducationChoices.channelOf`. Do not duplicate the agent resolution.
- [ ] **Step 5: Implement `recordEducationTerms`** in `PolicyApiImpl` (`@Transactional`):
  - Refuse a second record ("already has its education terms").
  - Save the row.
  - End the cover rows for DISABILITY if `!ptd` and CRITICAL_ILLNESS if `!ci`. Read how a coverage is ended elsewhere (`grep -n "class Coverage" -A40 policy/domain/Coverage.java` for an `end`/`terminate` method, as the funeral free-cover and term-account paths do). If the only option is deleting, delete: the row was created a moment ago in the same transaction and no claim can reference it.
  - `educationTerms` reads it. Add `GET /policies/{policyNumber}/education-terms` (roles: those that read the policy; 404 `EDUCATION_TERMS_NOT_FOUND`) and its YAML.
- [ ] **Step 6: Run the issuance tests, the policy contract test and `TenantTableRlsCoverageIntegrationTest`.** Expected: PASS.
- [ ] **Step 7: Commit:** `feat(policy): an education policy is priced by the formula and keeps its choices (policy V46)`.

### Task 4: The maturity pays the education fund

**Files:** modify `BenefitPayoutApiImpl.java`; test `BenefitPayoutApiIntegrationTest` (add V36, V46).

- [ ] **Step 1: Failing test:** an education policy with 3% inflation over 5 years has a MATURITY instalment of `maturityFund`, which is 100,000,000 × 1.03^5 rounded as the pricer rounds. Read it from `educationTerms`; never recompute it.
- [ ] **Step 2: Implement:** in `expandForIssuedPolicy`, read the terms **only for an education version**. This runs on every PolicyIssued, and about 68 test classes have no V46, so an ungated read fails inside the AFTER_COMMIT listener and loses their schedules.
  ```java
  Optional<BigDecimal> educationFund = productApi.resolveEducationBasis(productVersionId).education()
      ? policyApi.educationTerms(policyNumber).map(PolicyEducationTermsView::maturityFund) : Optional.empty();
  ```
  Also gate `PolicyApiImpl.educationTerms` itself on the version (`resolveEducationBasis(policy.version).education()`), so the GET endpoint on any other policy is a 404 without touching the table. Pass `base` to `ScheduleExpander.expand` only for MATURITY. Do this by expanding with `policy.sumAssuredAmount()` and replacing the MATURITY amount when the terms are present: the version has exactly one MATURITY row at 100% (Step 1 publish rule), so the fund is the amount. Instalments are Step 4: a choice of INSTALMENTS still schedules one MATURITY row at the fund for now. Step 4 turns it into instalments. Note this in the code comment.
- [ ] **Step 3: Run the benefitpayout tests.** Expected: PASS.
- [ ] **Step 4: Commit:** `feat(benefitpayout): an education policy matures at its priced education fund`.

### Task 5: Part A verification and the live demo

- [ ] Extend `bumaco-education-demo.sh`:
  - after the quote, open a case for the demo client (`ELIMU_CLIENT_PARTY_ID`, as `elimu-education-demo.sh` does);
  - its age must fall in 20–55: check the default party's date of birth on the dev DB first, and pick another if needed;
  - open it with `education` (TARGET 100,000,000, CI, lump sum), 60 months, MONTHLY;
  - assess, accept, wait for the policy;
  - GET `/policies/{n}/education-terms` and grep the premium.
- [ ] Apply V25 and V46 to the dev DB (`docker exec -i infra-postgres-1 psql -v ON_ERROR_STOP=1 -U postgres -d lifeplatform < …`), restart the backend, and run the demo.
- [ ] Run the affected classes: `UnderwritingApiIntegrationTest`, the underwriting contract test, the agent quotation tests, the issuance test, `PolicyContractTest`, the benefitpayout test, `ProductApiIntegrationTest`, `TenantTableRlsCoverageIntegrationTest`, and `ApplicationModulesTest` / the Modulith verification test (new cross-module calls: policy → underwriting api, benefitpayout → policy api; both already allowed — confirm).

## Part B — the screens (Tasks 6–9), impeccable skill

### Task 6: `EducationChoiceFields` — the options with live figures

**Files:** create `frontend/src/api/education.ts`, `frontend/src/features/underwriting/EducationChoiceFields.tsx`, `EducationChoiceFields.test.tsx`. Run `npm run generate:api` first; the types come from the YAML.

- A controlled component: `value: EducationChoiceForm`, `onChange`, `terms: EducationTerms` (from `GET /products/{p}/versions/{v}/education`), and `quote: EducationQuote | null`, `quoteError`.
- Fields, in this order. Each optional field shows only when `terms.offers*` is true:
  - "What the customer wants": radio, *An education target* / *What they can pay*.
  - Amount, labelled "Education target" or "Premium they can pay".
  - Checkboxes "Disability cover (PTD)" and "Critical illness cover".
  - "Inflation protection (% a year)", blank for none.
  - "How the education money is paid": radio, *At once* / *In instalments*; with instalments, "Over how many years" and "How often".
- Figures panel (`QuotationPreview`'s figures style): premium per payment, the education target, at maturity, paid at once on an event (75%), and with instalments "N × amount". Plain words throughout. No "PV" or "margin": those are for the actuary, not the customer.
- Tests:
  - hidden riders when not offered;
  - instalment fields only for instalments;
  - the amount label follows the mode;
  - `toEducationChoice` maps blanks (inflation '' → 0; LUMP_SUM drops years and frequency).

### Task 7: The calculator and the agent proposal

**Files:** modify `QuotationCalculatorPage.tsx`, `QuotationPreview.tsx` (and the page's test file).
- An education-formula version is detected from `GET …/education` (`education: true`).
- It replaces the sum-assured field with `EducationChoiceFields`, and keeps Term (months) plus Frequency (MONTHLY, QUARTERLY, ANNUALLY only).
- The quote is `POST …/education-quote` with the prospect's or client's date of birth, debounced the way the existing price calls are.
- Confirm sends `education` and `sumAssured = quote.originalSumAssured`.
- Test: a mocked education version shows the options and confirms with `education` in the body.
- Check `frontend/e2e` for specs that use the calculator's field names.

### Task 8: Staff open-case form and the case page

**Files:** modify `OpenUnderwritingCasePage.tsx`, `UnderwritingCaseDetailPage.tsx`; create `EducationChoicePanel.tsx` (+ test).
- On the open-case form, `UnitLinkedChoiceFields` (`OpenUnderwritingCasePage.tsx:621`) works through react-hook-form (`register`/`control`/`errors`), not value/onChange.
  - Give `EducationChoiceFields` that same react-hook-form interface, and adapt the calculator in Task 7 to it. Do not run two component styles.
  - The request gains `education`, and the sum assured is set from the live quote.
- The case page has no unit-linked panel. Copy `FuneralApplicationSummary` plus `getFuneralApplication`, with the 404 normalised to null (`UnderwritingCaseDetailPage.tsx` lines 6–8, 101–106). New panel "Education plan":
  - the choices in words;
  - today's figures from `GET …/education-quote`;
  - "Change" (PUT) while undecided.

### Task 9: The policy page

**Files:** create `frontend/src/features/policies/EducationTermsPanel.tsx` (+ test); modify `PolicyDetailPage.tsx`.
- Shown only when `GET /policies/{n}/education-terms` returns. Lines:
  - Education target;
  - At maturity (the fund);
  - Paid on an event (75%);
  - Covers (Death, plus the chosen riders);
  - Payment (at once, or N × amount over Y years);
  - Inflation protection;
  - Sold (by an agent or direct).
- Follow the policy page's no-rail `DetailLayout` record-card style (memory: policy page no-rail redesign).
- Screenshot at 150% (built preview, as in Step 1, if the dev server still fails).

### Task 10: Step verification

- [ ] Run the affected backend classes (Task 5 list) and vitest on `src/features/underwriting/` and `src/features/policies/`. Run `npx tsc --noEmit` and eslint on the changed files.
- [ ] Do a solo code review of `git diff main...education-formula-step2`, looking for bugs in the seams: case ↔ policy ↔ payout amounts, Budget mode, loading.
- [ ] Run the live demo.
- [ ] Hand over: say what was built, what is still owed (2c portal and public link; Steps 3–6), and ask to merge.

---

## Self-review (done while writing)

- **Approved plan, Step 2, coverage:**
  - choice entity and service (V25) → Task 1;
  - carried on the accepted quotation → Task 2;
  - editable on return-for-amendment → Task 1 Step 5 (re-priced on amendment) and Task 8 (Change while undecided);
  - calculator and pages → Tasks 6–8;
  - channel from the case → Task 1;
  - issuance by `quoteEducation` with loading on top → Task 3;
  - policy V46 → Task 3;
  - coverages DEATH 75% plus chosen riders, MATURITY = fund → Tasks 3–4;
  - public quote and portal → **deferred to 2c** (stated in Global Constraints). Raise this with the user.
- **Migration numbers:** underwriting has V24 as the latest → V25. Policy has V45 → V46. Product V36 is Step 1.
- **Names used across tasks:** `EducationChoice` (underwriting api), `EducationChoices` (application), `recordEducationChoice`, `educationChoice`, `educationQuote`, `PolicyEducationTermsView`, `recordEducationTerms`, `educationTerms`, `EducationChoice.channelFor`. These are consistent across Tasks 1–4.
- **Verify before coding (marked in steps):**
  - `UnderwritingCase` getter names;
  - `issuePolicy`'s return type and `IssueRequest` arity;
  - how a Coverage is ended;
  - the instalment bounds in `EducationPricer`;
  - the real test class names for the underwriting contract, agent quotation, issuance and benefitpayout.

## Plan review (2026-12-17): one reviewer against the code at 503a7069; findings verified, then folded in above

- **Critical: the channel.** An agent quotation's case has no agent of record and is filed DIRECT. Pricing on `salesChannel` would under-price commissioned sales and break Budget-mode proposals. Fixed: the channel is issuance's own agent resolution (registering agent, then agent of record). Verified at `AgentQuotationController.java:136-141` and `PolicyApiImpl.agentOfRecordFor`. The case still being filed DIRECT is a pre-existing reporting gap (IFRS 17 channel) and is raised with the user, not fixed here.
- **Critical: gate the benefitpayout read** of `policy.education_terms` on the version; it runs for every policy.
- **Important:**
  - `issuePolicy` returns `PolicyView`;
  - the paying term is pinned to the whole term (refused otherwise, null at issue);
  - amendment re-checks the target, including a changed sum assured;
  - `checkDecision` re-checks the target;
  - the customer portal (`CustomerProducts.apply`) refuses education before the guard goes;
  - V25 instalment bounds left to the pricer;
  - LUMP_SUM fields and inflation are normalised.
- **Minor:**
  - no group refusal needed;
  - the `QuotationDocuments` reason is END → `PREMIUM_RATED`;
  - the case page copies the funeral summary;
  - the fields use react-hook-form;
  - `openapi-omnichannel.yaml` is added;
  - test classes are named, and migrations go in per-class lists, never in `FuneralTestMigrations.ALL`;
  - the rating multiplier is intentionally not applied.
