# Nlolo Life Platform

A life-insurance administration platform for Tanzanian insurers: products, policies, premiums, claims, distribution and finance, run by staff and agents and used by customers through a portal.

## Language

### Sign-in

**Login**:
A person's account at the identity provider: the username and password they sign in with. A staff member, agent or customer has at most one.
_Avoid_: user account, IdP user, Keycloak user

**Identity provider**:
The separate service that holds logins and issues the tokens the platform trusts.
_Avoid_: realm, auth server

**Workspace**:
The console a signed-in person is acting in for one request: staff, agents, customers or regulator. One login may reach several workspaces.
_Avoid_: realm, portal (when meaning the console)

**Universal login**:
One sign-in page and one login for every workspace; the workspace is chosen after sign-in, not by which page was used.

**Job role**:
A staff duty carried by a login, such as Underwriter or Finance approver, that the platform's permissions build on.
_Avoid_: realm role, group

**Sign-in code**:
A short code texted to a staff member that they enter after their password on every sign-in.
_Avoid_: OTP, 2FA code

**Password reset**:
An agent or customer choosing a new password after proving they hold their phone, by typing a code texted to it. Staff cannot do this for themselves.
_Avoid_: recovery, forgot password

### Education formula cover

**Education formula plan**:
An education plan priced by the actuary's formula from assumptions on the product version, not from a rate table. Every option is the customer's own choice at sale.
_Avoid_: BUMACO product, formula product, rate-card education plan

**Education target**:
The education money the customer asks for, before inflation protection. It is the case's and the policy's sum assured.
_Avoid_: sum insured, cover amount

**Budget mode**:
Quoting from the premium the customer can pay; the formula works out the education target that premium buys.
_Avoid_: reverse quote

**Immediate benefit**:
The share of the education target (75% on the test figures) paid at once on the plan's one insured event: death, or permanent disability or critical illness where chosen.
_Avoid_: death benefit (on this plan), partial payout

**Education continuation**:
What happens after the plan's one claim is paid: premiums stop, any unpaid premiums from before it are waived, the other covers end, and the education money is still paid at the end of the term. The policy stays in force.
_Avoid_: waiver of premium, paid-up

**Education fund**:
The education money paid at the end of the term: the education target grown by any inflation protection.
_Avoid_: maturity value, cash value

**Education instalments**:
The education fund paid as a fixed amount on set dates from the maturity date (an annuity certain), with interest on the part not yet paid out built into the amount. Each is an ordinary maturity payout.
_Avoid_: annuity (unqualified), maturity instalment kind

**Formula commission**:
An education-formula plan's commission: the fixed amount on each payment that the premium was priced with, one for the first 12 months from commencement and one after. Paid to the selling agent alone; no commission plan or override applies.
_Avoid_: commission plan (for this plan), override

**In payment**:
An education plan that has matured but still has instalments to pay. Reports keep it as money still owed until the last instalment is paid.
_Avoid_: matured (when instalments remain)

**Commission basis**:
Whether an education plan is priced as an agent's sale or a direct sale. It is the agent issuance would pay: the agent of record, else the agent who registered the client. Quotation, case and policy always use the same one.
_Avoid_: sales channel (the IFRS 17 reporting field), channel

### Policy dates

**Issue date**:
The day the policy is written in the system: the date on the document. Not when cover or premiums start.
_Avoid_: start date

**Commencement date**:
The day cover starts. Usually the issue date, but a case may name an earlier or later one. Cover, maturity, payouts and the premium-paying term all count from it.
_Avoid_: issue date, inception (for this date)

**Premiums run from**:
The day a policy's premium cycle starts: the commencement date. A policy started in the past owes the premiums since then, billed at issue with their grace counted from the issue date; one starting in the future pays its first premium at issue for cover from its start. The exception is a migrated, converted or reinstated policy, whose earlier premiums were paid elsewhere: it is billed from the issue date.
_Avoid_: billing from the issue date
