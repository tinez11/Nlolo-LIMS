import { expect, test } from '@playwright/test';
import { fillSignIn } from './signIn';
import { codeTextedTo } from './smsGateway';

/**
 * The staff sign-in code, end to end (2026-12-01, ticket 06 of .scratch/own-java-login; Authentik's stage before): the
 * password on the sign-in page, then the sign-in texts a code through the SMS gateway (the local mock here), and the
 * code typed back opens the staff console.
 *
 * Dev runs with STAFF_SIGN_IN_CODE off, so this uses `e2e.sign-in-code`, which is asked for the code anyway
 * (app.login.sign-in-code.always-for). Its staff record has no phone, so the code goes to the phone on its login,
 * +255700000099.
 *
 * The backend allows one code a minute and five an hour for each person, in memory: run this more than five times in
 * an hour and the page says "Too many codes" instead, until the hour passes or the backend restarts.
 */
test('a staff member signs in with the code texted to them', async ({ page }) => {
  const asked = Date.now();
  await page.goto('/staff');
  await fillSignIn(page, 'e2e.sign-in-code');

  const codeField = page.getByLabel('Sign-in code');
  await expect(codeField).toBeVisible({ timeout: 30_000 });
  await expect(page.getByText('We sent a 6-digit code to the phone ending 99.', { exact: false })).toBeVisible();

  await codeField.fill(await codeTextedTo('255700000099', asked));
  await page.getByRole('button', { name: 'Continue' }).click();

  await page.waitForURL((url) => url.origin === 'http://localhost:5173' && url.pathname.startsWith('/staff'), {
    timeout: 30_000,
  });
  await expect(page.getByRole('heading', { name: 'Dashboard', exact: true })).toBeVisible({ timeout: 30_000 });
});
