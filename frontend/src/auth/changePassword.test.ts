import { describe, expect, it } from 'vitest';
import { changePasswordUrl } from './changePassword';

describe('changePasswordUrl', () => {
  it("opens the sign-in's change-password page on this origin and comes back to this page", () => {
    window.history.replaceState({}, '', '/customers/policies/POL-1');
    expect(changePasswordUrl()).toBe(
      `${window.location.origin}/login/change-password?return_to=%2Fcustomers%2Fpolicies%2FPOL-1`,
    );
  });

  it('carries the page path only: the sign-in accepts nothing else to come back to', () => {
    window.history.replaceState({}, '', '/staff/policies?tab=open#top');
    expect(changePasswordUrl()).toBe(`${window.location.origin}/login/change-password?return_to=%2Fstaff%2Fpolicies`);
  });
});
