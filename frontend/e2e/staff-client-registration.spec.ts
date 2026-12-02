import { expect, test } from '@playwright/test';
import { registerIndividualAsAgent } from './clients';
import { onboardRealAgent } from './commission';
import { selectAgentOfRecord } from './policies';
import { caseAwaitingManualIssue, selectUnderwritingCase } from './underwriting';

/**
 * Staff register a client (2026-12-02, .scratch/staff-client-registration).
 *
 * A walk-in comes to the office: staff register them from the Individuals list, with no agent attached. Their record
 * says they were registered directly. When their policy is issued, the issue form offers the agent picker -- it does
 * so exactly because no agent registered the client -- and the agent named there becomes the policy's agent of
 * record, which is what commission is attributed to.
 *
 * Runs as the administrator, who holds clients.edit, policies.issue and agents.view; the agent is onboarded by finance
 * (agents.manage), as the distribution spec does.
 */
test.describe('staff client registration', () => {
  test('staff register a walk-in, and the agent named at issue becomes the agent of record', async ({ browser }) => {
    test.slow();
    const financeContext = await browser.newContext({ storageState: 'e2e/.auth/staff-finance.json' });
    const agentId = await onboardRealAgent(await financeContext.newPage());
    await financeContext.close();

    const adminContext = await browser.newContext({ storageState: 'e2e/.auth/staff-admin.json' });
    const page = await adminContext.newPage();
    const name = `Walk In ${Date.now()}`;

    // From the list, on the Individual tab, saying no agent is attached.
    await page.goto('/staff/clients/individuals');
    await page.getByRole('link', { name: 'Register a client' }).click();
    await expect(page).toHaveURL(/\/staff\/clients\/new$/);
    await expect(page.getByRole('heading', { name: 'Register a client' })).toBeVisible();
    await expect(page.getByText(/No agent is attached now/)).toBeVisible();
    await registerIndividualAsAgent(page, name);

    // The record: registered directly, by a staff member -- no agent.
    await page.getByRole('link', { name: 'Send identity documents' }).click();
    await expect(page).toHaveURL(/\/staff\/parties\/[0-9a-f-]{36}/);
    await page.getByRole('tab', { name: 'Overview', exact: true }).click();
    const registeredBy = page.locator('dt').filter({ hasText: 'Registered by' })
      .locator('xpath=following-sibling::dd[1]');
    await expect(registeredBy).toContainText('· direct');

    // Issue: the picker is offered, because nobody introduced this client, and the agent named there is the agent of
    // record (the onboarded agent's party is Amina Owner).
    const caseId = await caseAwaitingManualIssue(page, '1500000.00', undefined, name);
    await page.goto('/staff/policies/new');
    await selectUnderwritingCase(page, caseId);
    await expect(page.getByText('Resolving product version…')).not.toBeVisible();
    await page.getByLabel('Sum assured').fill('1500000.00');
    await page.getByLabel('Premium', { exact: true }).fill('800.00');
    await selectAgentOfRecord(page, agentId);
    await page.getByLabel('Why is this being issued by hand?').selectOption('MIGRATION');
    await page.getByLabel('Reason for manual issue').fill('E2E staff-registered walk-in');
    await page.getByRole('button', { name: 'Issue policy' }).click();
    await expect(page).toHaveURL(/\/staff\/policies\/POL-[A-Z0-9]+$/, { timeout: 60_000 });

    const agentOfRecord = page.locator('dt').filter({ hasText: 'Agent of record' })
      .locator('xpath=following-sibling::dd[1]');
    await expect(agentOfRecord.getByRole('link')).toContainText('Amina Owner');
    await adminContext.close();
  });

  test("an agent's Onboard a customer is unchanged", async ({ browser }) => {
    const agentContext = await browser.newContext({ storageState: 'e2e/.auth/agent.json' });
    const page = await agentContext.newPage();
    await page.goto('/agents/customers/new');
    await expect(page.getByRole('heading', { name: 'Onboard a customer' })).toBeVisible();
    await expect(page.getByText(/No agent is attached now/)).not.toBeVisible();
    await agentContext.close();
  });
});
