# Setting up an education plan, step by step

This guide sets up a real kind of education plan from start to finish and explains every field, for someone who has never done it. Type the values shown and you can check the result against a printed rate card.

## 1. The plan we are setting up

**Elimu Education Plan.** A parent pays every month for five years. At the end of the five years the plan pays a lump sum for school fees. If the parent dies during the five years, the family is paid the same lump sum.

This is its printed rate card:

| Parent pays each month | Total paid in 5 years | Plan pays out |
|---:|---:|---:|
| 15,300 | 918,000 | 1,000,000 |
| 30,500 | 1,830,000 | 2,000,000 |
| 76,000 | 4,560,000 | 5,000,000 |
| 152,000 | 9,120,000 | 10,000,000 |
| 228,800 | 13,728,000 | 15,000,000 |
| 304,000 | 18,240,000 | 20,000,000 |

Four words you will meet:

- **Sum assured:** the amount the plan promises to pay (the last column).
- **Premium:** what the customer pays (the first column).
- **Term:** how long the plan runs, always in months. Five years is 60.
- **Maturity:** the day the term ends and the plan pays out.

**Where is the interest?** There isn't a separate interest rate on this plan. The customer pays 4,560,000 and is promised 5,000,000. The growth is already inside that promise. If you want a plan where the customer sees a balance earning, say, 5% a year, that is a different product type: see section 8.

## 2. Understanding rating

Rating is how the platform works out the premium. You do not type "76,000" anywhere. You give the platform a rate, and it calculates the premium for any customer and any amount.

### The base rate

The base rate is **the price for one year of every 1,000 of sum assured**.

Think of sugar. You set the price of one kilo, and the till works out the price of 5 kilos or 50. Here the "kilo" is 1,000 shillings of sum assured.

Our base rate is **182.4**. For a 5,000,000 plan:

| Step | Working | Result |
|---|---|---:|
| 1. How many thousands? | 5,000,000 ÷ 1,000 | 5,000 |
| 2. Price for a year | 5,000 × 182.4 | 912,000 |
| 3. Price for a month | 912,000 ÷ 12 | **76,000** |

76,000 is exactly what the card says.

### How to get the rate from a rate card

Work backwards from any row:

> monthly premium × 12 ÷ (sum assured ÷ 1,000)

For the 5,000,000 row: 76,000 × 12 ÷ 5,000 = **182.4**.

For a real product the actuary gives you the rates. Use this sum to check that they match the card.

### Why the rate table has ages, sex and smoker

An older person or a smoker is more likely to die during the term, so many products charge them more. The table lets you give each group its own rate.

The Elimu card charges everyone the same, so we put 182.4 in every box. Section 7 shows what happens when you vary it.

### Adjustments

An adjustment multiplies the price for certain customers:

- **1** means no change
- **1.10** means 10% more
- **0.95** means 5% less
- **0** is refused, because it would make the premium zero

We need one because the card is slightly dearer for small plans. Our rate gives 15,200 for the 1,000,000 plan, but the card says 15,300. So that group gets a multiplier of 15,300 ÷ 15,200 = **1.0066**.

### Instalment loadings

This is an extra percentage for customers who pay monthly or quarterly instead of once a year. With a monthly loading of 8, the 76,000 becomes 82,080.

The Elimu card's monthly prices are already final, so we leave the loadings blank.

### The whole calculation

> sum assured ÷ 1,000 × base rate × adjustment × loading ÷ payments in a year

The platform rounds once, at the very end.

## 3. Create the product

Sign in as an administrator (`staff.admin` on the test system). In the menu, go to **Configuration → Products** and start a new product.

| Field | Type this | What it means |
|---|---|---|
| Product code | `ELIMU-TEST-01` | A short unique code. It can never be used twice. |
| Product name | `Elimu Education Plan` | The name staff see. |
| Category | Education savings | The kind of product. |
| IFRS 17 portfolio | Endowment (fills itself in) | Where finance groups it in the accounts. |
| Default currency | `TZS` | |
| Description | `Five-year education plan. Pays a lump sum at the end, or on death.` | Optional. Helps staff choose the right product. |

Press **Create product**.

The product is now a **draft**. It cannot be sold until you publish a version. If you stop here, find it again under **Products → Drafts → Continue setup**.

## 4. Fill in the version

A **version** holds the prices and rules. The form has six steps.

### Step 1: Product type

Choose **Cash-value plan**. It is already selected.

This is the right type for a plan that promises a fixed amount. The other three are for accounts that earn interest.

### Step 2: Basics

| Field | Type this | What it means |
|---|---|---|
| Effective date | Today | The first day it can be sold. With a future date you cannot test it yet. |
| Stop selling on | Leave blank | Blank means keep selling. |
| TIRA filing reference | `TIRA/LIFE/2026/ELIMU-TEST` | The regulator's approval number. Use the real one for a real product. |
| TIRA approval date | Any past date | It cannot be in the future. |
| Expected profitability | Leave as it is | An accounting choice. Ask finance for a real product. |
| Measurement model override | Leave as it is | As above. |

### Step 3: Who can buy

| Field | Type this | What it means |
|---|---|---|
| Minimum entry age | `18` | The youngest person who can buy. |
| Maximum entry age | `60` | The oldest person who can buy. |
| Minimum term (months) | `60` | Five years. |
| Maximum term (months) | `60` | The same number in both means five years is the only choice. |
| Minimum sum assured | `1000000` | The smallest plan on the card. |
| Maximum sum assured | `20000000` | The largest plan on the card. |

An age or term outside these is **refused**. An amount outside them is only **flagged**, and the sale can continue.

The age is the parent's, because the parent is the person insured. It is not the child's age.

### Step 4: Pricing

This is the rating from section 2.

**Base rates**

1. Set **Ages from** `18` **to** `60` **every** `43`, then press **Fill bands**. You get one line, 18 to 60. (43 is simply how many ages there are from 18 to 60.)
2. Tick **Price smokers who didn't say**. A "Didn't say" column appears under Female and under Male.
3. Type `182.4` in all six boxes.

Do not skip the tick box. Many client records have no smoker status. Without that column, those people cannot be given a price.

An empty box means "we do not sell to this group". It does not mean free.

**Adjustments**

There is already one row, for all amounts. Change it into the first row below, then use **Add rating factor** for the others. Set the **Factor** to **Sum assured band** on every row.

| Band (just a label) | From | To | Multiplier |
|---|---:|---:|---:|
| 1M | 1000000 | 1999999.99 | 1.0066 |
| 2M | 2000000 | 4999999.99 | 1.0033 |
| 5M | 5000000 | 14999999.99 | 1 |
| 15M | 15000000 | 19999999.99 | 1.0035 |
| 20M | 20000000 | 20000000 | 1 |

- Each band ends one cent before the next starts, so no amount falls in a gap or in two bands.
- Do not add an Age or Smoker status row. Both are already in the base rates, so the customer would be charged twice. The form refuses it.

**Instalment loadings:** leave both blank.

> **Check before you move on.** Rates cannot be changed after publishing. To correct one, you publish a new version.

### Step 5: What it pays

**Benefits.** Keep the row that is there: **Death**, **Full sum assured**. If the parent dies, the family gets the whole amount.

**Payouts and free-look**

| Field | Type this | What it means |
|---|---|---|
| Free-look days | `15` | Days the customer may change their mind and get their premiums back. |
| Death benefit at least this % of premiums | Leave blank | Not needed. The death benefit is always more than the premiums paid. |
| Maturity row | **% of sum assured**, value `100` | At the end of five years, pay the full amount. |

**Cash value (optional).** This is what a customer gets if they stop early. For a quick first test you can leave this whole section empty; the plan then has no surrender value. To test stopping early, fill it in:

| Field | Type this | What it means |
|---|---|---|
| Actuarial basis reference | `ACT/2026/ELIMU-TEST` | The actuary's approval of the table. |
| Basis date | Any past date | When it was approved. |
| Paid-up basis | Proportionate | If they stop paying but keep the plan, the promise shrinks in line with what they paid. |
| Years before any value | `2` | Stopping before two full years are paid gives nothing back. |

Then press **Add policy year** for each row. Leave the age and paid-up boxes empty.

| Year | Value per 1,000 | On a 5,000,000 plan |
|---:|---:|---:|
| 2 | 110 | 550,000 |
| 3 | 275 | 1,375,000 |
| 4 | 510 | 2,550,000 |
| 5 | 820 | 4,100,000 |

These four values are made up for testing. A real table must come from the actuary.

**Loans.** Maximum loan: `50` if you filled in the cash values, which lets the customer borrow up to half of the plan's value. Type `0` if you did not.

### Step 6: Review

Check the summary, then press **Publish version**. If something is missing, the page lists it with a link to the right step.

Press **Publish and make active** to confirm. The product is now on sale.

## 5. Check the prices

1. Open the product and look under **Versions**. Check the base rates and multipliers against what you meant to type.
2. Go to **New business → Underwriting → New case**. `staff.senior` can do this.
3. Choose an applicant aged 18 to 60 whose record has a date of birth and sex.
4. Choose the Elimu plan, type a sum assured, and set the premium frequency to **Monthly**. The term fills itself in as 60.
5. The price appears at the bottom, before you save anything.

You should see:

| Sum assured | Monthly premium | Printed card | Total over 5 years |
|---:|---:|---:|---:|
| 1000000 | 15,300.32 | 15,300 | 918,019.20 |
| 2000000 | 30,500.32 | 30,500 | 1,830,019.20 |
| 3000000 | 45,750.48 | Not on the card | 2,745,028.80 |
| 5000000 | **76,000.00** | 76,000 | 4,560,000.00 |
| 10000000 | 152,000.00 | 152,000 | 9,120,000.00 |
| 15000000 | 228,798.00 | 228,800 | 13,727,880.00 |
| 20000000 | 304,000.00 | 304,000 | 18,240,000.00 |

Three rows differ from the card by up to 2 shillings, because a multiplier holds only four decimal places.

Open **How it was priced** under the price to see the rate, the yearly amount and the multiplier. This is the best way to understand rating: change the sum assured and watch each line move.

**Also check the limits:**

| Try | Expected |
|---|---|
| An applicant aged 61 or over | Refused: outside the ages |
| Changing the term | The box is locked at 60, the only term sold |

## 6. Sell one

1. Press **Open case** on the 5,000,000 example.
2. As `staff.senior`, record an assessment.
3. As `staff.underwriter`, accept the case.
4. The policy is issued. Open it and check three things: sum assured 5,000,000, premium 76,000 a month, and a maturity date five years after it starts.

## 7. Two changes to try

Publish each one as a **new version** of the same product. The form starts empty each time, so you fill in everything again. Policies already sold keep their old version.

**Charge older parents more.** In Base rates, use three age bands:

| Ages | Rate in every box | 5,000,000 plan, monthly |
|---|---:|---:|
| 18–35 | 180 | 75,000.00 |
| 36–50 | 190 | 79,166.67 |
| 51–60 | 200 | 83,333.33 |

Price the plan for a 30-year-old and then a 55-year-old. The premium should change.

**Pay school fees along the way.** Many parents want money during the plan, not only at the end. In step 5, change the maturity row to `60`, then press **Add a payout**:

| Kind | From year | To year | Basis | Value | Frequency |
|---|---:|---:|---|---:|---|
| Survival benefit | 3 | 4 | % of sum assured | 20 | Yearly |

On a 5,000,000 plan this pays 1,000,000 in year 3, 1,000,000 in year 4, and 3,000,000 at the end. The form then asks whether these payments come off the death benefit. **No** means the family still gets the full 5,000,000.

## 8. If you want a plan that shows interest

In Step 1, choose one of these instead:

| Type | What it is | Where the interest goes |
|---|---|---|
| Savings account | Pay in regularly, withdraw when needed | Rates → **Guaranteed interest rate (% a year)** |
| Term account | Pay in regularly, locked until the end | Rates → **Minimum rate** and **Maximum rate** |

Know this before choosing:

- There is no base rate to fill in. The customer decides how much to pay.
- If the parent dies, the family gets the **account balance**, not a promised 5,000,000.
- The product belongs in the Savings account portfolio. A draft moves there when you publish. A product already published as an Endowment cannot be changed, so create a new one.

## 9. What this plan does not do

- **Stopping premiums after a parent dies and still paying the school fees later.** This Cash-value plan pays the full amount straight away when the parent dies, and the plan ends. If you want the plan to pay part now, stop the premiums and still pay the education money at the end, use the **Education formula** plan in section 11.
- **A promised amount plus interest on top**, in one education plan.

## 10. If something goes wrong

| What you see | Why | What to do |
|---|---|---|
| No interest field | You are on Cash-value plan | Normal for this plan. See section 8. |
| "carries no base rate table, so it cannot be priced" | It was published with empty base rates | Publish a new version with rates. |
| "No base rate for age …, UNKNOWN" | The client's smoker status is not recorded, and the "Didn't say" boxes are empty | Record it on the client, or publish a new version with those boxes filled. |
| The product is not in the list when selling | It is still a draft, or its effective date is in the future | Check Drafts and the effective date. |
| The premium is 12 times too big or small | A monthly rate was typed. The base rate is for a **year**. | Multiply the monthly rate by 12 and publish a new version. |

## 11. The Education formula plan (Elimu Cover)

This is a second kind of education plan, priced by your actuary's formula instead of a rate card. It is the plan in the actuary's BUMACO workbook. The figures in this section are **test figures**: your actuary must confirm them before anything is sold.

### How it works

- The parent pays a **fixed amount** every month, quarter or year for the whole term (5 to 20 years).
- At the end of the term the plan pays the **education money**: all at once, or as fixed **instalments** (for example once a year for 4 years).
- If the parent **dies** during the term, the plan pays **75% of the education target at once**. Premiums **stop**, and the education money is **still paid in full** at the end of the term, to the beneficiary named on the policy. The customer may also choose **permanent disability** and **critical illness** cover. Each pays the same 75%, and the plan pays **only one** of them, whichever comes first.
- With **inflation protection**, the education money grows by a chosen percentage every year while the payment stays the same.
- The age of the parent does **not** change the price. Your actuary should confirm this.

Every one of these is chosen **per customer** when the plan is sold. The product only says which ones are offered.

### Set it up

1. Create the product as in section 3. Choose category **Education savings** and portfolio **Endowment**.
2. Open **Publish a version**. In **Product type**, choose **Education formula**.
3. Fill in **Basics** and **Who can buy** as in section 4. Entry ages are usually 20 to 55, and terms 60 to 240 months (5 to 20 years).
4. In **Pricing** you see three groups. Type the actuary's figures. The workbook's test figures are shown here.

**Money and expenses**

| Field | What it means | Test figure |
|---|---|---:|
| Interest rate % | What the money is assumed to earn each year | 9 |
| Profit margin % | Kept from each premium | 5 |
| Set-up cost | Once, when the policy starts | 25,000 |
| Admin cost a month | Running the policy | 3,000 |
| Cost growth % a year | How fast the admin cost rises | 5 |
| Collection cost % | Of each premium collected | 1 |

**Risk and benefits**

| Field | What it means | Test figure |
|---|---|---:|
| Death chance % a year | The chance a parent dies in a year | 0.89 |
| Paid on an event % | Of the education target, paid at once | 75 |
| Offer disability cover (tick) | The customer may add permanent disability cover | Ticked |
| Disability chance % a year | Permanent total disability | 0.2 |
| Offer critical illness cover (tick) | The customer may add critical illness cover | Ticked |
| Critical illness chance % a year | | 0.3 |
| Capital allowance % a year | Of the education target | 0.1 |

**Commission and payout**

| Field | What it means | Test figure |
|---|---|---:|
| Savings commission, first year % | Paid to the agent on the savings part | 2 |
| Savings commission, later years % | | 0.5 |
| Protection commission, first year % | Paid to the agent on the cover part | 15 |
| Protection commission, later years % | | 5 |
| Offer inflation protection (tick) | The customer may choose a yearly growth rate | Ticked |
| Offer payment in instalments (tick) | The customer may take the money in instalments | Ticked |
| Instalment interest % a year | Added to the money not yet paid out | 7 |

5. **What it pays** is filled in for you: death, and disability and critical illness if offered, each at 75% of the target, plus the education money at maturity. Check it and go on.
6. On **Review**, check the summary and publish.

There is no rate table and no base rate to fill in. The formula prices everything.

### Check the price

Quote the actuary's own sample and compare it with the workbook. Use a parent aged 30, five years, a target of 100,000,000, paid monthly, sold by an agent, no extra cover, paid as 4 yearly instalments:

| | Workbook | Platform |
|---|---:|---:|
| Each monthly payment | 1,496,276.53 | 1,496,276.53 |
| Each instalment | 27,591,412.77 | 27,591,412.77 |

A plan sold **direct** (no agent) costs slightly less, because no commission is paid. The same plan paid all at once costs 1,514,453.23 a month direct.

### Sell one

**Agent, Quotation calculator.**

1. Choose the person and the product. The education options appear instead of a sum assured.
2. Choose what the customer wants:
   - **An education target**: type the money needed, and the premium is worked out.
   - **What they can pay**: type the premium, and the target it buys is worked out.
3. Tick any extra cover, type an inflation rate if wanted, and choose **All at once** or **In instalments** (how many years and how often).
4. Type the **term** in whole years (60, 72 … 240 months) and how often the premium is paid. The figures appear on the right.
5. Press **Download the quotation as PDF** for the customer to take away. It shows what each payment is made of, what is paid at once on a claim, and how the education money is paid.
6. When the customer agrees, **Proceed**. The proposal is opened at the target the quotation showed, with the same options.

**Staff, Open an underwriting case.** The same options appear on the case form, and the case's sum assured fills itself from the quotation. You cannot type it.

**Underwriter.** The case page has an **Education plan** panel: the options in words and today's price. While the case is undecided you can **Change** the options, but not to ones that price a different target. To change the target, amend the case's terms. A loading is added on top of the formula's premium.

### After the sale

- **The policy page** has an **Education plan** card: the target, the money at the end, what a claim pays, the covers, and how it was sold.
- **A claim** (death, or a chosen cover). Register and settle it as any claim. It pays 75% of the target. Then:
  - the policy stays **Active**;
  - premiums stop, and any unpaid premiums from before the event are **waived**;
  - the other covers end;
  - a second claim is refused.

  The card shows **Claim paid**.
- **At maturity** the education money falls due. With instalments, the first is paid on the maturity date and the rest on their dates, even though the policy then shows **Matured**. The card counts **"3 of 4 still to pay"**.
- **If the parent dies after maturity** while instalments are still being paid, no claim is possible. Press **Record the parent's death** on the card instead. Every unpaid instalment then goes to the beneficiary.
- **Paying an instalment to the beneficiary.** The payout page says *"The parent has died: pay this to the beneficiary named on the policy"* and links to the beneficiaries. Type the beneficiary's own mobile money number; the parent's number is not offered. The beneficiary is sent the "we have paid" text.

### The agent's commission

The agent is paid the commission the premium was priced with, from the four commission rates above. No commission plan is used, and none can be set for this product: the agent's **Commission plan** panel shows **Set by the education formula** and the four rates instead.

- **Each payment earns a fixed amount**, worked out when the policy is issued: the savings rate on the whole premium, plus the protection rate's extra over it on the cover part. For the 5,000,000 example (5 years, monthly, an agent) that is **2,058.47** on each payment in the first 12 months and **560.97** on each payment after.
- **A direct sale earns nothing**, because its premium was priced with no commission.
- **Nobody above the agent earns an override** on this plan: the premium does not pay for one.
- **If the policy lapses** inside the clawback window, all the first-year commission is taken back, as on every product. A reversed payment takes back what that payment earned.

### For finance and the actuary

- Each instalment is booked as a maturity payment. The interest built into the instalments is not a separate line.
- In the IFRS 17 extract, a plan still paying instalments stays on the policies sheet with status **IN_PAYMENT**. Its premium is 0 and its sum assured is what is still owed, until the last instalment. **Your actuary's engine must accept this status.** In the regulator's returns the plan matures in the quarter its last instalment is paid.

### Not done yet

- The customer portal and the public quote link do not sell this plan yet. A customer asking online is told to ask an agent or the office.
- There is no lapse or surrender value: the actuary's workbook has none.
- If the first instalment is held for unpaid premiums, all the instalments wait for them.

### If something goes wrong

| What you see | Why | What to do |
|---|---|---|
| "An education plan runs whole years" | The term is not a multiple of 12 months | Use 60, 72 … 240 |
| "The premium is paid monthly, quarterly or yearly" | Single premium was chosen | Choose monthly, quarterly or yearly |
| "This product does not offer critical illness cover" | The cover was ticked, but the product does not offer it | Untick it, or publish a version that offers it |
| "The education target on this case is …, but the choice prices …" | The case's sum assured and the options disagree | Open the case at the target the quotation shows |
| "This education plan already paid its one claim" | A second claim on the same plan | Only one claim is paid; the education money is still due |
| "a death before maturity is a death claim" | Record the parent's death was used before maturity | Register a death claim instead |
