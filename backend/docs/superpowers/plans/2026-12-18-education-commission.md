# Education formula commission: the agent is paid what the premium priced

**Goal:** an Elimu Cover (education-formula) policy pays its agent exactly the commission its premium was priced
with, from the product's own four rates, instead of from a commission plan that nobody set and that could disagree
with the price.

**User decisions (2026-12-18):** build it ("b"); **1a** no override or supervisor commission on an education-formula
policy (the formula does not price it); **2a** the ordinary clawback rule applies (a lapse inside the window takes back
every first-year commission).

## The rule (from the workbook's Cash Flow tab, column X)

Commission on one payment = premium x savings rate(policy year) + target x (protection rate(year) - savings rate(year))
x (q death + q PTD if chosen + q CI if chosen) / payments a year. Year 1 = the first 12 months from commencement, at the
first-year rates; every later payment at the renewal rates. Nil on a DIRECT sale. Worked out once at issue, from the
formula premium (before any underwriting loading), rounded HALF_UP to cents: two amounts per policy.

## Tasks

1. **Product.** `EducationPricer` returns `commissionFirstYear` and `commissionRenewal` per payment on
   `EducationQuote`. Test: the user's 5,000,000 case.
2. **Policy.** `policy/V49__education_commission.sql` adds both to `education_terms`; issuance records them;
   `policy.PolicyActivated` carries `educationCommission {firstYear, renewal}` and `commencementDate` for an
   education plan sold by an agent.
3. **Billing.** `billing.PremiumCollected` carries the invoice's `dueDate`.
4. **Distribution.** `distribution/V14__education_commission.sql` adds the two amounts and the commencement date to
   `policy_projection`. At activation: the seller earns the first-year amount as FIRST_YEAR, no overrides, no plan
   read. On each later collection: FIRST_YEAR at the first-year amount while the invoice falls due inside the first
   12 months, RENEWAL at the renewal amount after. A reversed collection takes back what it earned, whichever tier.
   A commission plan (product-wide or an agent's own rate) is refused for an education-formula product, naming why.
   `GET /commission-plans/education-formula?productId=` returns the four rates, 404 for any other product.
5. **Console** (impeccable). The agent's commission panel shows "Set by the education formula" with the four rates
   for such a product, and no create form.
6. **Docs.** Setup guide and glossary.

## Verification
Affected backend classes (product, policy issuance, distribution listeners, billing), vitest for the panel, a live run
on the dev stack: an agent sells Elimu Cover, first premium paid, the agent's statement shows the first-year amount.
