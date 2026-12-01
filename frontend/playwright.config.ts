import { defineConfig, devices } from '@playwright/test';

/**
 * End-to-end against the REAL stack: the real sign-in (our own, in the backend), real backend, real Postgres.
 *
 * There are no fabricated JWTs anywhere in this suite, and that is a hard rule
 * rather than a preference. This project has twice shipped a completely green test
 * suite over a real credential path that did not work at all -- the M1 database role
 * and the M11 Keycloak claim mappers -- because every test minted its own identity.
 * A brand-new SPA doing PKCE against four realms is the highest-risk possible place
 * to repeat that, and mocked auth would pass whether or not `lifeplatform-spa`
 * exists in the realm at all.
 *
 * Prerequisites (see backend/infra/docker-compose.yml):
 *   docker compose -f ../backend/infra/docker-compose.yml up -d
 *   the backend on :8080 with the local profile (its dev-only /login/dev-token is what e2e/signIn.ts's apiToken uses)
 *   ../backend/scripts/seed-dev-data.sh (it makes the dev logins, backend/scripts/dev-logins.sql, before anything else)
 *   the backend on :8080 with SMS_GATEWAY_LIVE=true and the gateway left on the local mock (the default), so the
 *     public specs can read the texted codes from the mock's request journal
 */
const APP = 'http://localhost:5173';

export default defineConfig({
  testDir: './e2e',
  // Fails the run at once, with the fix, when the dev token endpoint can't mint a token (e2e/globalSetup.ts).
  globalSetup: './e2e/globalSetup.ts',
  // Auth is a real redirect chain through an external IdP; give it room. 90 seconds since Authentik (2026-11-23): its
  // silent sign-in costs about 3 seconds against Keycloak's under one, every page load makes one, and the sign-in setups
  // took 36-66 seconds on the first full run at two workers.
  timeout: 90_000,
  expect: { timeout: 10_000 },
  fullyParallel: false,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 1 : 0,
  workers: 1,
  reporter: process.env.CI ? [['github'], ['html', { open: 'never' }]] : [['list']],

  use: {
    baseURL: APP,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },

  projects: [
    { name: 'setup', testMatch: /.*\.setup\.ts/ },
    {
      name: 'staff',
      testMatch: /staff-.*\.spec\.ts/,
      dependencies: ['setup'],
      use: {
        ...devices['Desktop Chrome'],
        // Captures the sign-in's session cookie, not app tokens -- the SPA holds tokens in
        // memory only, so each page load re-authenticates silently against that
        // cookie. Which means this file exercises the real silent-SSO path too.
        storageState: 'e2e/.auth/staff.json',
      },
    },
    {
      // Signed out: the staff sign-in code and the password reset start from no session at all. They make their own
      // fixtures over the API, so they wait for no setup.
      name: 'public',
      testMatch: /public-.*\.spec\.ts/,
      use: { ...devices['Desktop Chrome'] },
    },
    {
      name: 'agents',
      testMatch: /agents-.*\.spec\.ts/,
      dependencies: ['setup'],
      use: {
        ...devices['Desktop Chrome'],
        storageState: 'e2e/.auth/agent.json',
      },
    },
  ],

  webServer: {
    command: 'npm run dev',
    url: APP,
    reuseExistingServer: !process.env.CI,
    timeout: 120_000,
  },
});
