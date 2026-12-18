import { screen, waitFor } from '@testing-library/react';
import { Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { getPayout } from '@/api/benefitPayouts';
import { getParty } from '@/api/party';
import { getLoanRepaidFromPayout, getPolicy } from '@/api/policies';
import type { PayoutInstalmentView } from '@/api/types';
import { useBenefitPayoutStore } from '@/store/benefitPayoutStore';
import { renderScreen } from '@/test/renderScreen';
import { PayoutPage } from './PayoutPage';

vi.mock('@/api/benefitPayouts');
vi.mock('@/api/party');
vi.mock('@/api/policies');
vi.mock('react-oidc-context', () => ({ useAuth: () => ({ user: { access_token: 'token' } }) }));

const MATURITY: PayoutInstalmentView = {
  instalmentId: '3c1d2e3f-4a5b-6c7d-8e9f-0a1b2c3d4e5f',
  policyNumber: 'POL-EDU1',
  kind: 'MATURITY',
  dueDate: '2031-12-17',
  originalAmount: { amount: '100000000.00', currencyCode: 'TZS' },
  currentAmount: { amount: '100000000.00', currencyCode: 'TZS' },
  restatementReason: null,
  status: 'DUE',
  statusReason: null,
  streamId: null,
  payeeRef: null,
  proofOfLifeMethod: null,
  reviewedBy: null,
  approvedBy: null,
  paymentRunId: null,
  attempts: 0,
  proofOfLifeRequired: false,
  paysBeneficiary: false,
};

function renderPage() {
  return renderScreen(
    <Routes>
      <Route path="/staff/payouts/:instalmentId" element={<PayoutPage />} />
    </Routes>,
    { route: `/staff/payouts/${MATURITY.instalmentId}` },
  );
}

beforeEach(() => {
  vi.clearAllMocks();
  useBenefitPayoutStore.setState({ instalment: {} });
  vi.mocked(getPolicy).mockResolvedValue({ policyholderPartyId: 'party-parent' } as never);
  vi.mocked(getParty).mockResolvedValue({ phoneNumber: '+255712000111' } as never);
  // A maturity says what it repaid of the policy's loans: nothing here.
  vi.mocked(getLoanRepaidFromPayout).mockResolvedValue({ repaid: { amount: '0.00', currencyCode: 'TZS' } } as never);
});

describe('PayoutPage review', () => {
  it("offers the client's own number on an ordinary payout", async () => {
    vi.mocked(getPayout).mockResolvedValue(MATURITY);
    renderPage();
    const payee = await screen.findByLabelText('Mobile money number it is paid to');
    await waitFor(() => expect(payee).toHaveValue('+255712000111'));
    expect(screen.queryByText(/pay this to the beneficiary/)).not.toBeInTheDocument();
  });

  it("an education maturity after the parent's death: says to pay the beneficiary, and never offers the parent's number", async () => {
    vi.mocked(getPayout).mockResolvedValue({ ...MATURITY, paysBeneficiary: true });
    renderPage();

    expect(await screen.findByText(/The parent has died: pay this to the beneficiary named on the policy/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'See the beneficiaries' }))
      .toHaveAttribute('href', '/staff/policies/POL-EDU1?tab=beneficiaries');
    expect(screen.getByText('The beneficiary named on the policy: the parent has died')).toBeInTheDocument();
    const payee = screen.getByLabelText("The beneficiary's mobile money number");
    expect(payee).toHaveValue('');
    expect(getParty).not.toHaveBeenCalled();
    expect(screen.queryByText(/The client's number on record/)).not.toBeInTheDocument();
  });
});
