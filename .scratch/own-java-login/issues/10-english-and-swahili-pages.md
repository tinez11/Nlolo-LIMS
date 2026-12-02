# 10: Every login page in English and Swahili

Status: resolved (2026-12-01, branch own-java-login)

**What to build:** message bundles for every login page and message, with the approved drafts' wording; the language choice on the page, defaulting to the browser's; the choice carried through the whole sign-in. Check every page against its approved draft, light and dark, at phone width.

Spec: "Behaviour" (pages).

**Blocked by:** 03, 05, 06, 07, 08, 09

- [x] Every page and message has both languages, no missing keys (a test fails on a missing one)
- [x] Each page matches its approved draft (screenshots at 150%)

## Comments

**2026-12-01, done.**
- **Look sweep (live, dev):** every page captured in English/light/1440 and Swahili/dark/390 -- sign-in refused, staff code, choose your own password, change password, signed out, session ended, link expired, error (+ the code page in Swahili dark) -- and checked against the approved drafts: the whole photo, the paper, the wording, the reveal, the rules, the code cells, the reference box. Captures in the session scratchpad (`t10/`).
- **Fixed in the sweep:** on a short page at phone width the photo floated down with a gap above it (the one-column grid stretched to the screen's height): phone layouts now start at the top (`align-content: start`, backend CSS and drafts).
- **Error page (new):** `SignInErrorPage` renders the approved error page, with a reference like `LP-XTV3-QGSF` that is also logged beside the status and the address, for any error on a sign-in address (`/login*`, `/oauth2/*`, `/connect/*`, `/userinfo`, `/.well-known/*`); API errors are untouched. The sign-in chain now also answers those requests' `/error` dispatch: before, it fell to the API's chain and every sign-in error came out as a bare 401 (that is what hid ticket 09's real logout error). A bad authorize request now answers 400 with the page.
- **SignInWordsTest 4:** English and Swahili name exactly the same words; every key a template uses is in both; every one-message page has its serial, title and lede in both; no word is empty. The whole login + iam suite (126 tests, incl. ModularityTests) passes after the chain change.
- The language choice (`?lang=`, a cookie, else the browser's) was built in ticket 02 and carries through every page.
- Swahili still wants a native speaker's check (user).
