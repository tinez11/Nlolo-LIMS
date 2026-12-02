# 01: Staff register a client, with no agent attached

Status: done (merged f04a142d 2026-12-02; full e2e passed with it)

**Blocked by:** `.scratch/own-java-login/issues/13` (merge the own sign-in first; queued by the user 2026-12-02)

**Why:** in the console only an agent can register a client (Sales › "Onboard a customer", `customers/new`, in
`AGENTS_SCREENS` only). So a walk-in client can't be added by the office, and every client the console creates is
tied to the agent who registered it. The backend already allows staff: `POST /parties/individuals` (and
`/parties/corporates`) accept `@access.can('clients.edit')`. This is a missing screen, not a missing rule. Designed
2026-09-14 (memory: project_staff_client_registration_queued).

**The user's flow:** a client walks in or applies → staff register them → staff name the agent of record when the
policy is issued (the issue form's agent picker appears exactly when a client has no registering agent).

**What to build:**

1. A staff route `clients/new` that mounts the EXISTING `OnboardCustomerPage`, made workspace-aware (the
   `PartyDetailPage realm="agents"` pattern), not a fork.
2. The staff variant differs in three ways:
   - the title "Register a client" (staff say Clients, not Customers);
   - one line saying no agent is attached now: the agent of record is named when the policy is issued;
   - on success, a link to the client's record (staff have a client page; agents see an id).
3. A "Register a client" button on both staff list pages (Individuals and Corporate/Group), `reach: 'drill-in'`, as
   New product / Onboard agent / New treaty do. No sidebar entry.
4. Gated on `clients.edit`: no button and no route for staff without it (check `useAccess`, as the other create
   buttons do).

**The frontend is built with the impeccable skill** (the user, 2026-12-02): load it before any UI edit; it reads
PRODUCT.md and DESIGN.md. Copy the nearest existing create-button pattern.

- [ ] Staff with `clients.edit` register an individual and a corporate client from the list pages
- [ ] The client's record shows no registering agent
- [ ] Issuing a policy for that client offers the agent picker; the agent named there gets the commission
- [ ] Staff without `clients.edit` see no button, and the route refuses them
- [ ] Agents' "Onboard a customer" unchanged
- [ ] Unit tests for the staff variant; one e2e spec for the whole path (register → issue → agent named →
  commission attributed); the agents onboarding e2e still passes

## Comments

**2026-12-02, built on branch `staff-client-registration` (b54e4759), not merged yet.**

- Built as designed: the list buttons (clients.edit only; Corporate/Group opens the Corporate tab), the staff route
  `clients/new` (permission map: clients.edit), and `OnboardCustomerPage workspace="staff"`. The page has the title
  "Register a client", one line that no agent is attached, a crumb back to the list, and no quotation path. On
  success it shows the existing "Send identity documents" link to the record.
- No backend change.
- Tests: vitest (5 staff-variant cases, 4 list-button cases) and design guards pass; tsc clean.
- e2e `staff-client-registration.spec.ts`:
  - staff register a walk-in, the record reads "· direct", issue offers the picker, and the agent of record is the
    named agent;
  - the agents' "Onboard a customer" is unchanged.
- The spec asserts the agent of record. It does not check a commission accrual, which needs a commission plan on the
  product; `staff-agent-commission` covers accrual from the agent of record.
- **Owed before merge:** the full e2e run (the user moved it to after this ticket), which runs this spec too, and a
  look at the rendered page and list buttons. Both wait for the backend to leave real-SMS mode.
