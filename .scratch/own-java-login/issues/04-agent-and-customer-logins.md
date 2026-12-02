# 04: Agent and customer logins, one per person

Status: resolved (2026-12-01, branch own-java-login)

**What to build:** the workspace-logins logic in-process, replacing `AuthentikWorkspaceLogins`, `AuthentikAgentLogins` and `AuthentikCustomerAccounts`, with the same rules: one login per person matched by `party_id`; granting joins the same person's login, never someone else's; revoking one workspace ends that person's sessions and refresh tokens; revoking the last closes the login. Agents and customers never get a code step.

Spec: "Login accounts".

**Blocked by:** 02

- [x] Agent page: give an agent a login; they sign in to the agent console
- [x] A customer invite on the same person joins the same login; both workspaces work
- [x] Revoking the agent workspace signs them out and leaves the customer one
- [x] A username belonging to another party is refused as today

## Comments

**2026-12-01, done.**
- **Live (dev stack, our own sign-in on):** as `staff.admin`, `POST /agents/831053a5-.../login` gave Juma Senior (party af5be302, the dev `agent.senior`) a login: `login.account` holds `agent.senior@example.tz`, workspace `agent`, his party, no password yet. With a known password set for the check (the texted temporary password goes to the mock gateway), he signed in at `/agents` and reached the agent Dashboard showing his own book; the token's `roles` [agent] and `party_id` his. A second give answered 409 "already has a login", as before.
- **LoginAdministrationIntegrationTest 9** (real Postgres, our own sign-in on): the switch wires OwnAgentLogins, OwnCustomerAccounts and OwnStaffLogins; an agent gets a login with no password; the same person's portal invite joins it (one id, both workspaces); someone else's login is never taken over (both refusals keep their wording); a staff login is never joined (U10); closing the agent workspace keeps the portal and deletes the refresh tokens; closing the last workspace closes the login, restoring opens it; a temporary password must be changed and is recorded in the history. ModularityTests and FirstAdministratorTest pass.

Built: `LoginAdministration` gains grantWorkspace / restoreWorkspace / revokeWorkspace; `OwnAgentLogins` (distribution) and `OwnCustomerAccounts` (omnichannel) replace the Authentik adapters behind the same switch, and both modules may now use `login::api`. The dev agent and customer logins made under Authentik (agent_login / portal rows naming Authentik ids) don't exist in `login.account`; ticket 11's re-seed recreates them.
