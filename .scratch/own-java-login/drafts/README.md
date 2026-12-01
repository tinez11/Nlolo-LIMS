# Sign-in page drafts ("Security print")

Approved by the user on 2026-12-01. These are the drafts ticket 01 asked for; the real pages are Thymeleaf templates built from them.

Open `index.html` in a browser. The dark bar in the corner switches screen, state and theme; `?bare` hides it. `review.css` and the bar are only for reviewing. The `T` table in `drafts.js` holds the proposed wording for both message bundles.

## Assets

- **`brand.jpg`**: the original Nlolo photograph, with the NLOLO wordmark above four people, 1536x1024. It comes from commit de13291b (`backend/keycloak/themes/lifeplatform/login/resources/img/brand.jpg`). The copy the Authentik pages used (`deploy/authentik/branding/brand.jpg`) had the wordmark edited out; the user asked for the original back.
- **The user's rule for the photo:** it is always shown whole, never cropped, and it stays still while the form scrolls.
- **`mark.svg`**: the Nlolo mark, from `deploy/authentik/branding/mark.svg`.
- **`fonts/`**: Archivo and Archivo Narrow from Google Fonts (OFL), self-hosted.

## Placeholders

- **Demo username and phone:** `0700 000 123`, and "ending 23", are made up.
- **Help number:** `0755 000 000` is a placeholder. The real pages take it from the `SUPPORT_PHONE` setting.
