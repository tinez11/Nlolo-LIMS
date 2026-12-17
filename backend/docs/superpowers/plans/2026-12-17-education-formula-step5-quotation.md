# Education Formula Cover, Step 5 — the education quotation document — Implementation Plan

> **For agentic workers:** superpowers:executing-plans, inline, no subagents (the user's standing preference).

**Goal:** `POST /quotations/pdf` prints an education plan's quotation — the actuary's "Customer Quotation" sheet in the platform's existing quotation layout — for a registered client or a prospect, priced by the same rules and commission basis as the saved quotation and the case; and the console offers the download instead of "the document is coming".

**Architecture:** `QuotationDocuments.quotation` gains an education branch (where it refuses today) that builds a `CustomerDocument` from the same `educationQuote` that `price` uses. No new design: the sheet's three parts map onto the existing header / table / totals / notes. `QuotationDocumentController` passes the caller's `party_id` so the PDF's commission basis is the saved quotation's.

## Global Constraints

- Branch `education-formula-step5` off `education-formula-step4` (dedba3bd). No merge, no full checks until the whole plan is done (user). Affected classes and vitest only; host Maven; vitest from PowerShell `C:`.
- **No new design** (user rule for PDFs): reuse `CustomerDocument(ISSUER, title, header(...), columns, rows, totals, signOff(...), false)` as `premium(...)` does. No actuarial PV or margin on a customer document.
- Commit explicit paths; Co-Authored-By line. Frontend: impeccable + DESIGN.md; check the BUILT preview and that `__COMPILER_RUNTIME={` appears once.

## The sheet, mapped (Customer Quotation tab, verified by reading the workbook)

| Sheet | Document |
|---|---|
| Prepared for / Policy term | header: proposer (existing `header`), extra fields "Age at entry", "Policy term" (N years), "Paid" (frequency), "Cover from" |
| YOUR FIXED PAYMENT / EDUCATION FUND AT MATURITY | totals: "Premium" (amount + frequency), "Education money at maturity" (the fund) |
| 01 What you pay: savings, life, PTD, CI, other costs, total; total contributions; inflation; final-year payment unchanged | table rows "Each payment: education savings / life protection / disability protection (if chosen) / critical illness protection (if chosen) / other costs"; totals "Annual equivalent", "Total over N years"; with inflation, a note that the payment stays the same while the fund grows by r% a year |
| 02 Protection for your family: death, PTD, CI immediate payments + the rule sentence | rows "Paid at once on death / on permanent disability (if chosen) / on critical illness (if chosen)" = immediateBenefit; note: the sheet's sentence, in the platform's words |
| 03 How you receive your education money: option, payment, instalment, duration/frequency, interest, total, additional interest | lump sum: row "Education money at the end of the term, on DATE" = maturityFund. Instalments: row "Education money: N instalments of", amount, from DATE, frequency; row "In all, with interest" = totalMaturityPayments; note "Instalments include interest of X% a year on the unpaid balance (TZS additional interest)" with X = the version's `annuityCreditingRatePercent` |
| Important information | note: "The premium's parts are a pricing breakdown, not a separate savings account." + the existing `TERMS_GOVERN` close and prospect notes (`signOff`) |

Columns: `Item` (TEXT) and `Amount (TZS)` (MONEY), as the premium document's table.

## Tasks

### Task 1: the document
- [ ] Failing test in `omnichannel/QuotationDocumentIntegrationTest` (has `text(Request)` rendering a PDF to text; add product V36 to its list): an education version (EducationTestFixtures), prospect aged 30, 60 months MONTHLY, TARGET 100,000,000 with CI and 4 yearly instalments → the text contains "Education quotation", the premium, "Critical illness", "Paid at once on death", "75,000,000.00", "4 instalments of", the instalment amount, "In all, with interest", "7% a year"; and does NOT contain "margin" or "PV". A lump-sum case with 3% inflation shows "Education money at the end of the term" with the fund and the inflation note.
- [ ] Implement `education(...)` beside `premium(...)`; call it from `quotation` in place of the refusal. `quotation(Request, UUID quotingAgentPartyId)` overload (the existing one passes null), mirroring `price`.
- [ ] `QuotationDocumentController.quotation` passes the `party_id` claim (parse as `AgentQuotationController.agentPartyId` does — move that helper to a small package-private `AgentParty` class in `omnichannel/infrastructure` and use it from both).
- [ ] Update `AgentQuotationFlowIntegrationTest`: the PDF step now returns 200 `application/pdf` instead of the 422.
- [ ] Run QuotationDocumentIntegrationTest, AgentQuotationFlowIntegrationTest, QuotationDocument contract tests if any, ModularityTests. Commit.

### Task 2: the console offers it
- [ ] `QuotationPreview`: the EDUCATION branch renders `DownloadQuotationButton` (as the other bases do, with `quotationRequest('EDUCATION', …)` including `education`) instead of the "coming" note; `QuotationCalculatorPage.test.tsx`'s education test expects the download and downloads with `education` in the request.
- [ ] Vitest underwriting; tsc; eslint; build + preview check (one React copy). Commit.

### Task 3: live check and close
- [ ] Download the education PDF from the dev backend (curl with a staff token, prospect body) and read its text; screenshot the calculator at 150%. As-built notes; memory.
