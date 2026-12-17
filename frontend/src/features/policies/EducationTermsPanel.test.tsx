import { screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { getPolicyEducationTerms } from '@/api/education';
import { renderScreen } from '@/test/renderScreen';
import { EducationTermsPanel } from './EducationTermsPanel';

vi.mock('@/api/education');

const TERMS = {
  policyNumber: 'POL-EDU1', mode: 'TARGET', amount: 100000000, ptd: false, ci: true, inflationPercent: 3,
  payout: 'INSTALMENTS', instalmentYears: 4, instalmentFrequency: 'ANNUAL', channel: 'AGENT',
  originalSumAssured: 100000000, maturityFund: 115927407.43, immediateBenefit: 75000000,
  instalmentAmount: 31985000.5, instalmentCount: 4, formulaPremium: 1600000,
};

beforeEach(() => vi.clearAllMocks());

describe('EducationTermsPanel', () => {
  it('says what the plan pays, in words, from the terms fixed at issue', async () => {
    vi.mocked(getPolicyEducationTerms).mockResolvedValue(TERMS as never);
    renderScreen(<EducationTermsPanel policyNumber="POL-EDU1" />);

    expect(await screen.findByText('Education plan')).toBeInTheDocument();
    expect(screen.getByText('TZS 100,000,000.00')).toBeInTheDocument();
    expect(screen.getByText('TZS 115,927,407.43, with inflation protection of 3% a year')).toBeInTheDocument();
    expect(screen.getByText(/4 instalments of TZS 31,985,000.50/)).toBeInTheDocument();
    expect(screen.getByText('TZS 75,000,000.00, and premiums stop')).toBeInTheDocument();
    expect(screen.getByText('Death, critical illness')).toBeInTheDocument();
    expect(screen.getByText('By an agent')).toBeInTheDocument();
    // The actuary's figures are not shown on the policy.
    expect(screen.queryByText(/margin|PV/i)).not.toBeInTheDocument();
  });

  it('after its one claim: says the claim was paid and the education money is still to come', async () => {
    vi.mocked(getPolicyEducationTerms).mockResolvedValue({
      ...TERMS, eventDate: '2027-03-01', eventClaimId: '0b6f1e2d-3c4b-5a69-8778-695a4b3c2d1e',
    } as never);
    renderScreen(<EducationTermsPanel policyNumber="POL-EDU1" />);

    expect(await screen.findByText('Claim paid')).toBeInTheDocument();
    expect(screen.getByText(/TZS 75,000,000.00, for an event on/)).toBeInTheDocument();
    expect(screen.getByText(/The education money is still paid at the end of the term/)).toBeInTheDocument();
    expect(screen.queryByText('Paid at once on a claim')).not.toBeInTheDocument();
  });

  it('draws nothing for a policy that is not an education plan', async () => {
    vi.mocked(getPolicyEducationTerms).mockResolvedValue(null);
    const { container } = renderScreen(<EducationTermsPanel policyNumber="POL-TERM" />);
    await vi.waitFor(() => expect(getPolicyEducationTerms).toHaveBeenCalledWith('POL-TERM'));
    expect(container).toBeEmptyDOMElement();
  });
});
