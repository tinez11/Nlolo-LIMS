/**
 * Runs once, before any spec: can the suite mint API tokens at all?
 *
 * Specs build their fixtures over the API with `apiToken`, which uses the sign-in's dev-only token endpoint
 * (2026-12-01, ticket 11 of .scratch/own-java-login). It exists only when the backend runs with the local profile, and
 * it needs the dev logins (backend/scripts/dev-logins.sql). Without either, every spec that builds a fixture fails, which
 * reads like two hundred separate bugs; this says it once, with the fix.
 */
export default async function globalSetup(): Promise<void> {
  let response: Response;
  try {
    response = await fetch('http://localhost:5173/login/dev-token', {
      method: 'POST',
      body: new URLSearchParams({ username: 'staff.admin', password: 'devpassword' }),
    });
  } catch (cause) {
    throw new Error('Nothing answers at http://localhost:5173. Start the dev stack, the backend and Vite first.', { cause });
  }
  if (response.ok) return;

  throw new Error(
    response.status === 404
      ? 'The backend has no dev token endpoint: run it with the local profile (app.login.dev-tokens is on there only).'
      : response.status === 401
        ? 'The sign-in refused staff.admin / devpassword. Create the dev logins:\n\n' +
            '  cd backend && source scripts/seed-lib.sh && ensure_dev_logins\n'
        : `The sign-in refused a dev token for staff.admin: ${response.status} ${await response.text()}`,
  );
}
