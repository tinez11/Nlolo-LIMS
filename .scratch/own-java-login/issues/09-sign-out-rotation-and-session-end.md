# 09: Sign-out, refresh-token rotation, and the end of a session

Status: ready-for-agent

**What to build:** sign-out revokes the access and refresh tokens and ends the login session, then shows the signed-out page. **Refresh-token rotation on:** each refresh issues a new refresh token and the old one stops working. The 10-hour session cap and the "session expired" page. The console's `/oauth/revoke/` proxy goes (Vite and Caddy); revocation is called directly, with CORS for the console origin only.

Spec: "Tokens", "Behaviour".

**Blocked by:** 02

- [ ] After sign-out, a refresh token lifted before it is refused
- [ ] A used refresh token is refused on second use
- [ ] A session past 10 hours lands on the session-expired page

## Comments
