import type { AuthContextProps } from 'react-oidc-context';
import { ISSUER } from './realms';

/**
 * Where the console revokes tokens (Authentik migration, 2026-11-19). Authentik 2026.8.5's revoke endpoint sends no
 * CORS headers, so a browser on the console's origin cannot call it directly. The console calls this same-origin path
 * instead; the Vite dev server forwards it to Authentik's `/application/o/revoke/`, and so does Caddy on the app domain.
 * Our own sign-in (2026-12-01) answers its own revoke address on this origin, which discovery names; this path goes
 * when Authentik does (.scratch/own-java-login ticket 12).
 */
export const REVOCATION_PATH = '/oauth/revoke/';

/** Why someone is signed out: they pressed Sign out, or their 10-hour session ended (sessionCap.ts). */
export type SignOutReason = 'signed-out' | 'session-ended';

/**
 * Where the browser lands after signing out (2026-12-01, ticket 09). Our own sign-in has a page for each reason --
 * "You're signed out" and "Your session has ended" -- on this origin, registered with it as the only places a sign-out
 * may send the browser. Authentik had neither: the console's own start page.
 */
export function afterSignOutUrl(reason: SignOutReason, issuer: string = ISSUER): string {
  const origin = window.location.origin;
  return new URL(issuer).origin === origin ? `${origin}/login/${reason}` : `${origin}/`;
}

/**
 * Signing out: revoke the access and refresh tokens, then end the sign-in session.
 *
 * The revoke is what makes a refresh token lifted before sign-out useless. A failed revoke must not keep anyone signed
 * in, so the redirect follows either way (oidc-client-ts's own `revokeTokensOnSignout` would abandon the sign-out
 * instead).
 */
export async function signOut(
  auth: Pick<AuthContextProps, 'revokeTokens' | 'signoutRedirect'>,
  reason: SignOutReason = 'signed-out',
): Promise<void> {
  try {
    await auth.revokeTokens();
  } catch {
    // The redirect below still ends the session; the refresh token then lapses within its 30 idle minutes.
  }
  await auth.signoutRedirect({ post_logout_redirect_uri: afterSignOutUrl(reason) });
}
