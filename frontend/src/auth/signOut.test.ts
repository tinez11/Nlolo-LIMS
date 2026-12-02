import { describe, expect, it, vi } from 'vitest';
import { afterSignOutUrl, signOut } from './signOut';

const authWith = (revoke: () => Promise<void>) => {
  const calls: string[] = [];
  return {
    calls,
    auth: {
      revokeTokens: vi.fn(async () => {
        calls.push('revoke');
        await revoke();
      }),
      signoutRedirect: vi.fn(async () => {
        calls.push('redirect');
      }),
    },
  };
};

describe('signOut', () => {
  it('revokes the tokens, then ends the sign-in session', async () => {
    const { auth, calls } = authWith(async () => undefined);
    await signOut(auth);
    expect(calls).toEqual(['revoke', 'redirect']);
  });

  it('still ends the session when revoking fails', async () => {
    const { auth, calls } = authWith(async () => {
      throw new Error('network down');
    });
    await signOut(auth);
    expect(calls).toEqual(['revoke', 'redirect']);
  });

  it("lands on the sign-in's page for the reason (2026-12-01)", async () => {
    const own = window.location.origin;
    expect(afterSignOutUrl('signed-out')).toBe(`${own}/login/signed-out`);
    expect(afterSignOutUrl('session-ended')).toBe(`${own}/login/session-ended`);

    const { auth } = authWith(async () => undefined);
    await signOut(auth);
    expect(auth.signoutRedirect).toHaveBeenCalledWith({ post_logout_redirect_uri: `${own}/login/signed-out` });
    await signOut(auth, 'session-ended');
    expect(auth.signoutRedirect).toHaveBeenLastCalledWith({ post_logout_redirect_uri: `${own}/login/session-ended` });
  });
});
