import { ISSUER } from './realms';

/** Authentik's change-password flow (Authentik migration, ticket 06 of the cut-over, 2026-11-19). */
const FLOW = 'lifeplatform-change-password';

/**
 * "Change password": the sign-in's own page, not a form of the console's. It asks for the current password, then a new
 * one twice under the platform's password rules, signs the person's other devices out, and the platform texts them
 * that their password changed. Afterwards it sends the browser back to this page: it accepts only a page path on the
 * console's own origin, so the query string is not carried.
 *
 * Our own sign-in (2026-12-01, .scratch/own-java-login ticket 07) serves it on the console's own origin at
 * /login/change-password; Authentik, until the cut-over removes it, at its flow address.
 * (Until 2026-11-19 this was Keycloak's application-initiated update-password action.)
 */
export function changePasswordUrl(issuer: string = ISSUER): string {
  const path = window.location.pathname;
  const authOrigin = new URL(issuer).origin;
  if (authOrigin === window.location.origin) {
    return `${authOrigin}/login/change-password?return_to=${encodeURIComponent(path)}`;
  }
  return `${authOrigin}/if/flow/${FLOW}/?return_to=${path}`;
}
