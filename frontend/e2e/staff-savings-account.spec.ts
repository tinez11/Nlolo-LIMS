import { expect, test, type Browser } from '@playwright/test';
import { confirmRequestedPayments } from './payments';
import { asAdmin } from './admin';
import { dmy } from './dates';
import { caseAwaitingManualIssue, SAVINGS_PRODUCT, selectUnderwritingCase } from './underwriting';

/**
 * A savings account, through the real stack (product step 3).
 *
 * The fixture is a SAVE-PLAN-01 policy commenced on the 1st of the month three months ago, so the
 * month-end drain -- every ten seconds under the `local` profile, hourly elsewhere -- has completed
 * months to post the moment money arrives. Nothing here sets a balance directly: every figure on the
 * screen arrived through a top-up collected by the payment rail, exactly as a customer's would.
 */

function firstOfMonthThreeMonthsAgo(): string {
  const date = new Date();
  date.setDate(1);
  date.setMonth(date.getMonth() - 3);
  const month = String(date.getMonth() + 1).padStart(2, '0');
  return `${date.getFullYear()}-${month}-01`;
}

/** An in-force savings policy, issued as admin, as every other fixture in this suite is. */
async function savingsPolicy(browser: Browser): Promise<string> {
  return asAdmin(browser, async (page) => {
    const caseId = await caseAwaitingManualIssue(page, '2000000.00', SAVINGS_PRODUCT);
    await page.goto('/staff/policies/new');
    await selectUnderwritingCase(page, caseId);
    await expect(page.getByText('Resolving product version…')).not.toBeVisible();
    await page.getByLabel('Sum assured').fill('2000000.00');
    await page.getByLabel('Premium', { exact: true }).fill('50000.00');
    // MIGRATION so the policy is in force on arrival -- see e2e/policies.ts.
    await page.getByLabel('Why is this being issued by hand?').selectOption('MIGRATION');
    await page.getByLabel('Reason for manual issue').fill('E2E fixture: savings account');
    await page.getByLabel('Commencement date').fill(dmy(firstOfMonthThreeMonthsAgo()));
    await page.getByLabel('Policy term (months)').fill('180');
    await page.getByRole('button', { name: 'Issue policy' }).click();
    // 60s: issuance answers only after the whole AFTER_COMMIT chain -- see e2e/policies.ts.
    await expect(page).toHaveURL(/\/staff\/policies\/POL-[A-Z0-9]+$/, { timeout: 60_000 });
    return page.url().split('/').pop() as string;
  });
}

test.describe('a savings account', () => {
  // Customer service requests the money movements (accounts.transact) and the admin signs (accounts.approve), since
  // staff permissions (2026-10-26).
  test.use({ storageState: 'e2e/.auth/staff-service.json' });
  // An underwriting case, a second underwriter's decision and a manual issue, then a collection
  // through the rail and a month-end drain, then a second person in their own context. None of
  // that is the behaviour under test; it is the cost of reaching it.
  test.setTimeout(240_000);

  test('is funded by a top-up, withdrawn from with two people, and files a statement', async ({ page, browser }) => {
    const policyNumber = await savingsPolicy(browser);

    await page.goto(`/staff/policies/${policyNumber}`);
    await page.getByRole('tab', { name: 'Account' }).click();
    await expect(page.getByText('Nothing on the ledger yet')).toBeVisible({ timeout: 20_000 });

    // Money in: a top-up, collected by the mock rail and credited on confirmation.
    // On the one Deposit page (2026-11-07), from the page header's Deposit (the Account tab's own went 2026-12-19),
    // For: Savings, by mobile money. A monthly account opens on Premium, so Savings is chosen.
    await page.getByRole('link', { name: 'Deposit', exact: true }).click();
    await page.getByLabel('For', { exact: true }).selectOption('SAVINGS');
    await expect(page.getByLabel('For', { exact: true })).toHaveValue('SAVINGS');
    await page.getByLabel('How is it being paid?').selectOption('MOBILE_MONEY');
    await page.getByLabel('Phone number').fill('+255700000002');
    await page.getByLabel(/^Amount/).fill('100000.00');
    await page.getByRole('button', { name: 'Send request' }).click();
    await expect(page.getByText('Mobile-money request sent')).toBeVisible({ timeout: 60_000 });
    await page.goto(`/staff/policies/${policyNumber}`);
    // Credited once a second finance person confirms the money came (2026-10-27).
    await confirmRequestedPayments(browser, policyNumber);

    // Credited once payment confirms it -- a poll, not an assumption about timing. NO policy fee is
    // expected for the three past months: the month-end drain (every ten seconds here) has already
    // passed over them while the account held nothing, and a month on an account never paid into
    // posts nothing by design. Month-end interest and fees are proven in MonthEndIntegrationTest;
    // what this proves is the money path through the real rail.
    const ledger = page.getByRole('table', { name: 'Ledger' });
    await expect(async () => {
      await page.reload();
      await page.getByRole('tab', { name: 'Account' }).click();
      await expect(ledger.getByText('Savings deposit', { exact: true })).toBeVisible();
      await expect(ledger.getByText('Allocation charge', { exact: true })).toBeVisible();
    }).toPass({ timeout: 60_000 });
    // 100,000 in, 5% held back in policy year 1.
    await expect(page.getByText('TZS 95,000.00').first()).toBeVisible();
    // No balance on the ledger ever goes below zero -- the database refuses one.
    for (const text of await ledger.locator('tbody tr td:last-child').allTextContents()) {
      expect(text).not.toMatch(/-/);
    }

    // Money out: requested by customer service, approved by someone else.
    await page.getByRole('button', { name: 'Withdraw', exact: true }).click();
    await page.getByLabel('Amount').fill('10000.00');
    await page.getByLabel('Mobile-money number').fill('+255700000009');
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.getByRole('button', { name: 'Request savings withdrawal', exact: true }).last().click();

    // The requester cannot approve. Customer service does not hold accounts.approve, so it is offered no approval at
    // all (2026-10-26); the two-people rule for a finance requester is pinned by AccountPanel's own tests.
    await expect(page.getByText(/requested by /).first()).toBeVisible({ timeout: 20_000 });
    await expect(page.getByRole('button', { name: 'Approve', exact: true })).toHaveCount(0);

    const policyUrl = page.url();
    await asAdmin(browser, async (adminPage) => {
      await adminPage.goto(policyUrl);
      await adminPage.getByRole('tab', { name: 'Account' }).click();
      await adminPage.getByRole('button', { name: 'Approve', exact: true }).click();
      await adminPage.getByRole('button', { name: /^Pay TZS/ }).click();
      // REQUESTED from the rail, not paid -- and the page must not claim otherwise. The mock rail may confirm it at
      // once, and the tab rereads itself while it waits (2026-10-28), so the row may already have moved to past requests.
      await expect(
        adminPage.getByText(/The payment has been requested from the provider\.|Mobile money · \+255700000009/).first(),
      ).toBeVisible({ timeout: 20_000 });
    });

    // A statement for this year, filed as a PDF and listed.
    const year = new Date().getFullYear();
    await page.reload();
    await page.getByRole('tab', { name: 'Account' }).click();
    const fromField = page.getByLabel('From');
    await fromField.fill(dmy(`${year}-01-01`));
    await page.getByLabel('To').fill(dmy(`${year}-12-31`));
    await page.getByRole('button', { name: 'Show statement' }).click();
    await expect(page.getByText(/^Closing balance/)).toBeVisible({ timeout: 20_000 });
    await page.getByRole('button', { name: 'Generate PDF' }).click();
    await expect(page.getByText('Filed as a PDF. It is listed below.')).toBeVisible({ timeout: 30_000 });
    const popup = page.waitForEvent('popup');
    // `exact`: the statement table above (2026-10-08) carries "Download the savings statement as
    // PDF" and "... as Excel", which save a file and open no popup -- and a substring match took
    // the first of those instead of the filed statement's own "Download".
    await page.getByRole('button', { name: 'Download', exact: true }).first().click();
    await popup;
  });
});

test.describe('customer service on a savings account', () => {
  // Customer service may request movements on the account, but not record a transfer in or propose an adjustment:
  // those are finance's (accounts.approve). This was the underwriter, who no longer reads accounts at all (2026-10-26).
  test.use({ storageState: 'e2e/.auth/staff-service.json' });
  test.setTimeout(180_000);

  test('sees the account but is not offered a transfer in or an adjustment', async ({ page, browser }) => {
    const policyNumber = await savingsPolicy(browser);
    await page.goto(`/staff/policies/${policyNumber}`);
    await page.getByRole('tab', { name: 'Account' }).click();
    await expect(page.getByRole('button', { name: 'Withdraw', exact: true })).toBeVisible({ timeout: 20_000 });
    await expect(page.getByRole('button', { name: 'Record transfer in' })).toHaveCount(0);
    await expect(page.getByRole('button', { name: 'Propose adjustment' })).toHaveCount(0);
  });
});
