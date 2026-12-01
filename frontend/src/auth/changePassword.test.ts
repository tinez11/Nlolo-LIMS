import { describe, expect, it } from 'vitest';
import { changePasswordUrl } from './changePassword';

describe('changePasswordUrl', () => {
  it("opens Authentik's change-password flow and comes back to this page", () => {
    window.history.replaceState({}, '', '/customers/policies/POL-1');
    expect(changePasswordUrl('http://localhost:9100/application/o/lifeplatform/')).toBe(
      'http://localhost:9100/if/flow/lifeplatform-change-password/?return_to=/customers/policies/POL-1',
    );
  });

  // Our own sign-in (2026-12-01) is on the console's own origin.
  it("opens our own sign-in's change-password page on this origin and comes back to this page", () => {
    window.history.replaceState({}, '', '/staff/policies?tab=open#top');
    expect(changePasswordUrl(window.location.origin)).toBe(
      `${window.location.origin}/login/change-password?return_to=%2Fstaff%2Fpolicies`,
    );
  });

  it('carries the page path only: Authentik accepts nothing else to come back to', () => {
    window.history.replaceState({}, '', '/staff/policies?tab=open#top');
    expect(changePasswordUrl('http://localhost:9100/application/o/lifeplatform/')).toBe(
      'http://localhost:9100/if/flow/lifeplatform-change-password/?return_to=/staff/policies',
    );
  });
});
