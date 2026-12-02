/**
 * "Change password": the sign-in's own page (2026-12-01, .scratch/own-java-login ticket 07), not a form of the
 * console's. It asks for the current password, then a new one twice under the platform's password rules, signs the
 * person's other devices out, and the platform texts them that their password changed. Afterwards it sends the browser
 * back to this page: it accepts only a page path on the console's own origin, so the query string is not carried.
 *
 * (Keycloak's update-password action until 2026-11-19, then Authentik's flow until 2026-12-01.)
 */
export function changePasswordUrl(): string {
  return `${window.location.origin}/login/change-password?return_to=${encodeURIComponent(window.location.pathname)}`;
}
