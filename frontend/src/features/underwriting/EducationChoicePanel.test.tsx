import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { getCaseEducationQuote, getEducationChoice, getEducationTerms, recordEducationChoice } from '@/api/education';
import { getActiveSnapshot } from '@/api/products';
import { renderScreen } from '@/test/renderScreen';
import { EducationChoicePanel } from './EducationChoicePanel';

vi.mock('@/api/education');
vi.mock('@/api/products');

const VIEW = {
  caseId: 'case-edu', productId: 'prod-edu', status: 'OPEN', requestedTermMonths: 60, premiumFrequency: 'MONTHLY',
  sumAssured: { amount: '100000000.00', currencyCode: 'TZS' },
};
const CHOICE = {
  mode: 'TARGET', amount: 100000000, ptd: false, ci: false, inflationPercent: 0, payout: 'LUMP_SUM',
  instalmentYears: null, instalmentFrequency: null,
};
const QUOTE = {
  premium: 1514453.23, originalSumAssured: 100000000, maturityFund: 100000000, immediateBenefit: 75000000,
  instalmentAmount: null, instalmentCount: 0,
};

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(getEducationChoice).mockResolvedValue(CHOICE as never);
  vi.mocked(getCaseEducationQuote).mockResolvedValue(QUOTE as never);
  vi.mocked(getActiveSnapshot).mockResolvedValue({ productVersionId: 'ver-edu' } as never);
  vi.mocked(getEducationTerms).mockResolvedValue({
    immediateBenefitPercent: 75, offersPtd: true, offersCi: true, offersInflation: true, offersInstalments: true,
  } as never);
});

describe('EducationChoicePanel', () => {
  it('shows the options in words and what they cost today', async () => {
    renderScreen(<EducationChoicePanel view={VIEW as never} canChange={false} />);
    expect(await screen.findByText('An education target of TZS 100,000,000.00')).toBeInTheDocument();
    expect(screen.getByText('Death')).toBeInTheDocument();
    expect(screen.getByText('All at once at the end of the term')).toBeInTheDocument();
    expect(await screen.findByText('TZS 1,514,453.23')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Change' })).not.toBeInTheDocument();
  });

  it('changes the options while undecided, and shows the new figures', async () => {
    vi.mocked(recordEducationChoice).mockResolvedValue({ ...CHOICE, ci: true } as never);
    renderScreen(<EducationChoicePanel view={VIEW as never} canChange />);
    await userEvent.click(await screen.findByRole('button', { name: 'Change' }));
    await userEvent.click(screen.getByLabelText('Critical illness'));
    vi.mocked(getEducationChoice).mockResolvedValue({ ...CHOICE, ci: true } as never);
    await userEvent.click(screen.getByRole('button', { name: 'Save options' }));

    await waitFor(() => expect(recordEducationChoice).toHaveBeenCalledWith('case-edu',
      expect.objectContaining({ mode: 'TARGET', amount: 100000000, ci: true, ptd: false, payout: 'LUMP_SUM' })));
    expect(await screen.findByText('Death, critical illness')).toBeInTheDocument();
  });

  it('says so when the options no longer price, in the server\'s words', async () => {
    vi.mocked(getCaseEducationQuote).mockRejectedValue({
      kind: 'validation', status: 422, detail: 'An education plan runs whole years: give the term as 12, 24 … 240 months, not 66',
    });
    renderScreen(<EducationChoicePanel view={VIEW as never} canChange={false} />);
    expect(await screen.findByText(/These options no longer price/)).toBeInTheDocument();
  });

  it('draws nothing for a case that is not an education plan', async () => {
    vi.mocked(getEducationChoice).mockResolvedValue(null);
    const { container } = renderScreen(<EducationChoicePanel view={VIEW as never} canChange />);
    await waitFor(() => expect(getEducationChoice).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
  });
});
