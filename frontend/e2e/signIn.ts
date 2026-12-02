import { expect, type APIRequestContext, type Locator, type Page } from '@playwright/test';

/**
 * Every sign-in the suite makes, through the REAL sign-in: our own, inside the backend (2026-12-01, ticket 11 of
 * .scratch/own-java-login; Authentik before). The browser's, on the sign-in page; the API's, with the dev-only token
 * endpoint. No mocked provider and no fabricated JWT, anywhere -- see playwright.config.ts for why that is a rule.
 *
 * The sign-in page is ONE page on the console's own address (/login): Username, Password, "Log in". It is found by
 * what it says, not its markup.
 *
 * What a saved storageState holds is the sign-in's session cookie (LP_SIGNIN), not app tokens: the console keeps
 * tokens in memory only, so each page load of a spec signs in again, silently, against that cookie. The session lasts
 * ten hours -- but it lives in the backend's memory, so a backend restart ends it: re-run the auth setup projects
 * (`--no-deps` reuses stale state).
 */

const APP = 'http://localhost:5173';
/** Every dev test user's password (backend/scripts/dev-logins.sql). */
export const DEV_PASSWORD = 'devpassword';

/** Fills the sign-in page and submits it. The page must already be on its way there. */
export async function fillSignIn(page: Page, username: string, password: string = DEV_PASSWORD): Promise<void> {
  await page.getByLabel('Username').fill(username, { timeout: 30_000 });
  await page.getByLabel('Password', { exact: true }).fill(password);
  await page.getByRole('button', { name: 'Log in' }).click();
}

export interface SignInOptions {
  /** The console to open: '/staff', '/agents' or '/customers'. */
  console: string;
  username: string;
  password?: string;
  /** What the console shows once the person is in. The Dashboard heading unless said otherwise. */
  landing?: (page: Page) => Locator;
  /** Where to save the session for the specs that run as this person. */
  state?: string;
}

const dashboard = (page: Page) => page.getByRole('heading', { name: 'Dashboard', exact: true });

/**
 * Opens a console, which sends the browser to the sign-in page; signs in there; waits to be back in that console with
 * its landing page drawn; and saves the session when asked to.
 *
 * If this fails on the sign-in page, the usual causes are: the backend is down (it serves /login through the Vite
 * proxy), or the user has no login (backend/scripts/dev-logins.sql, applied by the seed's ensure_dev_logins).
 */
export async function signIn(page: Page, options: SignInOptions): Promise<void> {
  await page.goto(options.console);
  await page.waitForURL((url) => url.origin === APP && url.pathname === '/login', {
    timeout: 30_000,
    waitUntil: 'domcontentloaded',
  });
  await fillSignIn(page, options.username, options.password);
  await page.waitForURL((url) => url.origin === APP && url.pathname.startsWith(options.console), { timeout: 30_000 });
  await expect((options.landing ?? dashboard)(page)).toBeVisible({ timeout: 30_000 });
  if (options.state) await page.context().storageState({ path: options.state });
}

/**
 * A real access token for a dev test user, for the specs that build their fixtures over the API: the sign-in's
 * dev-only token endpoint (DevTokens; on in the backend's local profile only, refused in production). The password goes
 * through the same check as the sign-in page, and the token carries the same claims as a browser sign-in's.
 */
export async function apiToken(http: APIRequestContext, username: string, password: string = DEV_PASSWORD): Promise<string> {
  const response = await http.post(`${APP}/login/dev-token`, { form: { username, password } });
  expect(response.ok(), `The sign-in refused a dev token for ${username}: ${response.status()} ${await response.text()}`)
    .toBeTruthy();
  const token = ((await response.json()) as { access_token?: string }).access_token;
  if (!token) throw new Error(`No access_token for ${username}`);
  return token;
}
