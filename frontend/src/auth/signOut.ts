import type { AuthContextProps } from 'react-oidc-context';

/** Why someone is signed out: they pressed Sign out, or their 10-hour session ended (sessionCap.ts). */
export type SignOutReason = 'signed-out' | 'session-ended';

/**
 * Where the browser lands after signing out (2026-12-01, .scratch/own-java-login ticket 09): the sign-in's own pages,
 * "You're signed out" and "Your session has ended", on this origin -- the only places, besides the console itself, a
 * sign-out may send the browser (the sign-in registers them).
 */
export function afterSignOutUrl(reason: SignOutReason): string {
  return `${window.location.origin}/login/${reason}`;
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
