# 09: Sign-out, refresh-token rotation, and the end of a session

Status: resolved (2026-12-01, branch own-java-login)

**What to build:** sign-out revokes the access and refresh tokens and ends the login session, then shows the signed-out page. **Refresh-token rotation on:** each refresh issues a new refresh token and the old one stops working. The 10-hour session cap and the "session expired" page. The console's `/oauth/revoke/` proxy goes (Vite and Caddy); revocation is called directly, with CORS for the console origin only.

Spec: "Tokens", "Behaviour".

**Blocked by:** 02

- [x] After sign-out, a refresh token lifted before it is refused
- [x] A used refresh token is refused on second use
- [x] A session past 10 hours lands on the session-expired page

## Comments

**2026-12-01, done.**
- **Live (dev, our own sign-in on):** the console's own **Sign out** button revoked both tokens (`/oauth2/revoke` 200, 200) and landed on "You're signed out" (`/login/signed-out`); the refresh token lifted before then answered `invalid_grant`; opening the console again went to `/login`. The session cap's sign-out lands on "Your session has ended" (`/login/session-ended`). A sign-out naming a foreign address is refused and the browser stays on this one. Rotation itself was proven in ticket 02 (an old refresh token is `invalid_grant` after one use).
- **Bug found and fixed on the way:** the first live sign-out was refused (`invalid_token ... sid`). The browser sends the sign-in's session cookie (`LP_SIGNIN`, path /) with every API call, and session-fixation protection in the API's own security chain gave that session a NEW id on each authenticated call: the sign-in then no longer matched the `sid` in its ID tokens, so sign-out (and silent re-sign-in) broke. The API chain now never touches a session (`sessionFixation().none()`, `iam.infrastructure.SecurityConfig`).
- **Tests:** `ChangePasswordIntegrationTest.anApiCallLeavesTheSignInSessionAlone` sends a REAL bearer token signed with the sign-in's key (MockMvc's `jwt()` skips the bearer filter, and a first version using it passed on the bug -- checked); it FAILS without the fix (the session id went 1 to 2) and passes with it. The iam package and security integration tests (83), SignInCodeIntegrationTest, vitest src/auth 54 (afterSignOutUrl and the session-ended reason), tsc clean.

Built:
- `SignOutPages`: `/login/signed-out` and `/login/session-ended`, on `login/notice.html`, "Log in again". Both are registered as the console client's only extra post-logout addresses (exact-match, so nothing else can be named).
- Console: `signOut(auth, reason)` lands on our page for the reason; the 10-hour cap passes `session-ended`; under Authentik both still land on the start page.
- **Kept until ticket 12:** the console's `/oauth/revoke/` path and its Vite/Caddy forwarding (Authentik only; our own sign-in's revoke address comes from discovery).
