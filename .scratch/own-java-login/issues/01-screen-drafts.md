# 01: Impeccable drafts of every screen the login change touches

Status: done (approved Security print look, b932151a)

**What to do:** With the impeccable skill, draft each screen in spec "Screens" as static HTML in the current green branded look (the Authentik login look, `deploy/authentik/branding/`, and DESIGN.md), in English and Swahili, light and dark, phone and desktop. First check the code for any other screen the change touches and add it. Show the user; nothing in tickets 02-10 builds a page before the user approves its draft.

Screens: sign-in page 1 (username); page 2 (password, wrong password — a locked login reads the same); staff SMS code (send again, too many codes, no phone on file); set a new password (rules, must-change); change password; signed out; session expired; error page; the `/reset` hand-back.

Spec: "Screens".

**Blocked by:** none

- [ ] Drafts written under `.scratch/own-java-login/drafts/` and shown to the user
- [ ] Every page in both languages, light and dark, at phone width
- [ ] The user approved each screen (approval recorded under Comments)

## Comments

**2026-12-01, look approved by the user ("okay its good").**
- The first draft kept the Authentik "Split leaf" look; the user rejected it ("not good", photo cropped).
- Redesign through impeccable: the user chose **"Security print"** (the sign-in as a trusted identity document; seed:c4fae695e8ce02d7). Brief: `.impeccable/surfaces/scratch-own-java-login-drafts-index-html.md`.
- User changes during review: the ORIGINAL photo with the NLOLO wordmark (from de13291b, not the Authentik-edited copy) is back; the photo is always shown whole and pinned (only the form scrolls); no ground colour behind it; the form column narrow and close to the photo.
- Drafts: `.scratch/own-java-login/drafts/` (index.html, login.css, drafts.js; review.css is only the review bar). Fonts Archivo + Archivo Narrow, self-hosted.
- The wording additions listed in the first draft (username hint, "pauses for 15 minutes", username segment with "Not you?", help line, live password rules, Show button, Swahili) were shown with the look; the Swahili still wants a native speaker's check.

**2026-12-01, changed by the user after approval:** sign-in is ONE page with username and password together, not two ("the hacker wouldn't know if the username or the password is incorrect"). One message for every refusal; neither field is marked red. The staff SMS code stays a step after the password. Drafts updated (screen "1. Sign in").
