# 04: Agent and customer logins, one per person

Status: ready-for-agent

**What to build:** the workspace-logins logic in-process, replacing `AuthentikWorkspaceLogins`, `AuthentikAgentLogins` and `AuthentikCustomerAccounts`, with the same rules: one login per person matched by `party_id`; granting joins the same person's login, never someone else's; revoking one workspace ends that person's sessions and refresh tokens; revoking the last closes the login. Agents and customers never get a code step.

Spec: "Login accounts".

**Blocked by:** 02

- [ ] Agent page: give an agent a login; they sign in to the agent console
- [ ] A customer invite on the same person joins the same login; both workspaces work
- [ ] Revoking the agent workspace signs them out and leaves the customer one
- [ ] A username belonging to another party is refused as today

## Comments
