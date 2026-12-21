import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { grantAccess, grantRoles } from '@/test/access';
import type { AccountView, WithdrawalView } from '@/api/types';
import { success } from '@/store/createResourceSlice';
import { useAccumulationStore } from '@/store/accumulationStore';
import { usePolicyStore } from '@/store/policyStore';
import type { PolicyView } from '@/api/types';
import { AccountPanel } from './AccountPanel';
import { renderScreen as render } from '@/test/renderScreen';

vi.mock('react-oidc-context', () => ({
  useAuth: () => ({ user: { access_token: 'token-for-staff-one' } }),
}));
vi.mock('@/auth/claims', () => ({
  readIdentity: () => ({ subject: 'staff-one' }),
  canSeeFinance: () => true,
}));

const money = (amount: string) => ({ amount, currencyCode: 'TZS' });

const account: AccountView = {
  policyNumber: 'POL-1',
  status: 'OPEN',
  balance: money('94000.00'),
  totals: { paidIn: money('100000.00'), paidOut: money('0.00'), interest: money('0.00'), charges: money('0.00') },
  openedOn: '2026-01-01',
  closedReason: null,
  closedOn: null,
  entries: [
    { entryId: 'e1', seq: 1, type: 'TOP_UP', amount: money('100000.00'), balanceAfter: money('100000.00'),
      effectiveDate: '2026-02-01', postedAt: '2026-02-01T08:00:00Z', sourceType: 'topup', sourceRef: 'topup:1',
      reversesEntryId: null, reason: 'Top-up from +255700000002', createdBy: 'staff-one', approvedBy: null },
    { entryId: 'e2', seq: 2, type: 'WITHDRAWAL', amount: money('-6000.00'), balanceAfter: money('94000.00'),
      effectiveDate: '2026-02-02', postedAt: '2026-02-02T08:00:00Z', sourceType: 'withdrawal', sourceRef: 'withdrawal:1',
      reversesEntryId: null, reason: null, createdBy: 'staff-one', approvedBy: 'finance-two' },
    { entryId: 'e3', seq: 3, type: 'REVERSAL', amount: money('6000.00'), balanceAfter: money('100000.00'),
      effectiveDate: '2026-02-03', postedAt: '2026-02-03T08:00:00Z', sourceType: 'reversal', sourceRef: 'reversal:e2',
      reversesEntryId: 'e2', reason: 'Withdrawal payment failed', createdBy: 'system', approvedBy: null },
  ],
};

/**
 * The account panel against a loaded store, with no network. It stubs the loads, because the panel
 * fires them on mount and this test is about what a loaded account looks like.
 *
 * It also holds the render-loop fix: an earlier version selected `data ?? []` inside a Zustand
 * selector, a fresh array on every call, and the page went blank in the browser while every other
 * test was green. Rendering it here at all is the regression test -- the loop throws "Maximum update
 * depth exceeded" before any assertion runs.
 */
beforeEach(() => {
  useAccumulationStore.setState({
    account: { 'POL-1': success(account) },
    withdrawals: {},
    topUps: {},
    adjustments: {},
    deposit: {},
    termAccount: {},
    loadAccount: async () => {},
    loadMovements: async () => {},
    loadDeposit: async () => {},
    loadTermAccount: async () => {},
  });
});

const termAccount = (status: 'RUNNING' | 'MATURED' | 'AWAITING_PAYEE') => ({
  policyNumber: 'POL-1',
  ratePercent: 5.25,
  maturityDate: '2028-10-21',
  status,
  defaultPayeeRef: status === 'AWAITING_PAYEE' ? null : '+255700000777',
  maturedOn: status === 'RUNNING' ? null : '2028-10-21',
});

// A finance officer, as the page reads it now: permissions, not the token (2026-10-26).
beforeEach(() => grantRoles('FINANCE_OFFICER'));

describe('AccountPanel on a term account', () => {
  it('shows the locked rate and maturity, takes money in, and offers no withdrawal', () => {
    // Both sides of the counter, so "no withdrawal" is not merely a permission missing.
    grantRoles('FINANCE_OFFICER', 'CUSTOMER_SERVICE_REP');
    useAccumulationStore.setState({ termAccount: { 'POL-1': success(termAccount('RUNNING')) } });
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.getByText('5.25% a year')).toBeInTheDocument();
    expect(screen.getByText(/Nothing can be withdrawn or surrendered until it matures/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Withdraw' })).not.toBeInTheDocument();
    // Money in is taken from the page header's Deposit (2026-12-19), not a second button here.
    expect(screen.queryByRole('link', { name: 'Deposit' })).not.toBeInTheDocument();
  });

  it('once matured and waiting, offers finance the payee form and takes nothing in', () => {
    useAccumulationStore.setState({ termAccount: { 'POL-1': success(termAccount('AWAITING_PAYEE')) } });
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.getByRole('button', { name: 'Record payee and pay' })).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Deposit' })).not.toBeInTheDocument();
  });
});

describe('AccountPanel', () => {
  it('leads with the balance and what the server summed in and out, then the ledger newest first', () => {
    render(<AccountPanel policyNumber="POL-1" />);
    const band = screen.getByText('Balance', { selector: 'dt' }).closest('dl')!;
    expect(band).toHaveTextContent('BalanceTZS 94,000.00');
    expect(band).toHaveTextContent('Paid inTZS 100,000.00');
    expect(band).toHaveTextContent('Paid outTZS 0.00');
    const ledger = screen.getByRole('table', { name: 'Ledger' });
    const rows = within(ledger).getAllByRole('row');
    // The header, then the reversal first, naming what it reverses.
    expect(rows[1]).toHaveTextContent('Reversal');
    expect(rows[1]).toHaveTextContent(/reverses the savings withdrawal of /);
    // No ledger line numbers (2026-12-19): they meant nothing to a reader.
    expect(ledger).not.toHaveTextContent('#');
    expect(rows[2]).toHaveTextContent('Savings withdrawal');
    // Money out in its own column, unsigned.
    expect(rows[2]).toHaveTextContent('TZS 6,000.00');
    expect(rows[2]).not.toHaveTextContent('-');
    expect(rows[3]).toHaveTextContent('Savings deposit');
  });

  it('shows what is waiting, says it updates itself, and rereads the account while it waits', () => {
    vi.useFakeTimers();
    const loadAccount = vi.fn(async () => {});
    const waiting: WithdrawalView = {
      withdrawalId: 'w-1', policyNumber: 'POL-1', amount: money('40000.00'), payeeRef: 'Amina Owner', status: 'APPROVED',
      requestedBy: 'staff-two', requestedAt: '2026-10-28T08:00:00Z', approvedBy: 'staff-one', approvedAt: '2026-10-28T09:00:00Z',
      method: 'EFT', payeeBank: 'CRDB Bank', payeeBranch: 'Kariakoo', payeeAccountName: 'Amina Owner', payeeAccountNumber: '0150123',
    };
    useAccumulationStore.setState({ withdrawals: { 'POL-1': success([waiting]) }, loadAccount });
    try {
      render(<AccountPanel policyNumber="POL-1" />);
      const strip = screen.getByRole('region', { name: /Waiting/ });
      expect(strip).toHaveTextContent('Bank transfer to CRDB Bank, Kariakoo · Amina Owner · 0150123');
      expect(strip).toHaveTextContent('waiting for finance to make the bank transfer');
      expect(strip).toHaveTextContent('Updates by itself every few seconds');
      const before = loadAccount.mock.calls.length;
      vi.advanceTimersByTime(5000);
      expect(loadAccount.mock.calls.length).toBe(before + 1);
    } finally {
      vi.useRealTimers();
    }
  });

  it('lists a paid withdrawal under past requests with how it was paid, and nothing as waiting', () => {
    useAccumulationStore.setState({
      withdrawals: {
        'POL-1': success([{
          withdrawalId: 'w-1', policyNumber: 'POL-1', amount: money('6000.00'), payeeRef: '+255700000009', status: 'PAID',
          requestedBy: 'staff-two', requestedAt: '2026-02-02T08:00:00Z', approvedBy: 'staff-one', approvedAt: null,
          method: 'MOBILE_MONEY',
        }]),
      },
    });
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.queryByRole('region', { name: /Waiting/ })).not.toBeInTheDocument();
    const past = screen.getByRole('table', { name: 'Past requests' });
    expect(past).toHaveTextContent('Mobile money · +255700000009');
  });

  // One Deposit (2026-12-19 savings review): the page header's. Two buttons for one act read as two acts.
  it('leaves Deposit to the page header', () => {
    grantRoles('CUSTOMER_SERVICE_REP', 'FINANCE_OFFICER');
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.queryByRole('link', { name: 'Deposit' })).not.toBeInTheDocument();
  });

  it('says a savings deposit recorded by hand waits for a second finance person', () => {
    useAccumulationStore.setState({
      topUps: {
        'POL-1': success([{
          topUpId: 't-1', policyNumber: 'POL-1', amount: money('25000.00'), payerRef: '—', status: 'REQUESTED' as const,
          requestedBy: 'staff-one', requestedAt: '2026-11-07T08:00:00Z', method: 'CASH' as const, reference: 'RC-104',
          receivedOn: '2026-11-07',
        }]),
      },
    });
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.getByRole('region', { name: /Waiting/ }))
      .toHaveTextContent('Cash · RC-104 · recorded by');
    expect(screen.getByRole('region', { name: /Waiting/ }))
      .toHaveTextContent('waiting for a second finance person to confirm it under Approvals');
  });

  it('asks a bank transfer for the bank, branch, account name and number -- and not a phone number', async () => {
    grantRoles('CUSTOMER_SERVICE_REP');
    const user = userEvent.setup();
    render(<AccountPanel policyNumber="POL-1" />);
    await user.click(screen.getByRole('button', { name: 'Withdraw' }));
    expect(screen.getByLabelText('Mobile-money number')).toBeInTheDocument();
    await user.click(screen.getByRole('radio', { name: 'Bank transfer' }));
    expect(screen.queryByLabelText('Mobile-money number')).not.toBeInTheDocument();
    for (const label of ['Bank', 'Branch', 'Account name', 'Account number']) {
      expect(screen.getByLabelText(label)).toBeInTheDocument();
    }
    await user.type(screen.getByLabelText(/Amount/), '1000');
    await user.click(screen.getByRole('button', { name: 'Continue' }));
    expect(await screen.findByText('Give the bank to transfer to')).toBeInTheDocument();
    expect(screen.getByText('Give the bank account number')).toBeInTheDocument();
  });

  it('offers finance the adjustment, but not the withdrawal or a transfer in', () => {
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.getByRole('button', { name: 'Propose adjustment' })).toBeInTheDocument();
    // Requesting a withdrawal is customer service's (accounts.transact, 2026-10-26); the server would refuse it.
    expect(screen.queryByRole('button', { name: 'Withdraw' })).not.toBeInTheDocument();
    // Transfer in is gone from the screens (2026-11-07, the user).
    expect(screen.queryByRole('button', { name: 'Record transfer in' })).not.toBeInTheDocument();
  });

  it('lets finance reject a withdrawal, saying why -- never their own request', async () => {
    const reject = vi.fn(async () => {});
    const waiting: WithdrawalView = {
      withdrawalId: 'w-9', policyNumber: 'POL-1', amount: money('40000.00'), payeeRef: '+255700000009', status: 'REQUESTED',
      requestedBy: 'staff-two', requestedAt: '2026-10-29T08:00:00Z', approvedBy: null, approvedAt: null, method: 'MOBILE_MONEY',
    };
    useAccumulationStore.setState({ withdrawals: { 'POL-1': success([waiting]) }, rejectWithdrawal: reject });
    const user = userEvent.setup();
    render(<AccountPanel policyNumber="POL-1" />);
    await user.click(screen.getByRole('button', { name: 'Reject' }));
    const confirm = screen.getByRole('button', { name: 'Reject savings withdrawal' });
    expect(confirm).toBeDisabled();
    await user.type(screen.getByLabelText('Why is it rejected?'), 'The customer cancelled it');
    await user.click(confirm);
    expect(reject).toHaveBeenCalledWith('POL-1', 'w-9', 'The customer cancelled it');
  });

  it('offers customer service the withdrawal, but not the adjustment', () => {
    grantRoles('CUSTOMER_SERVICE_REP');
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.getByRole('button', { name: 'Withdraw' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Propose adjustment' })).not.toBeInTheDocument();
  });

  it('on a deposit shows the term and its rate, and offers no money movement but the adjustment', () => {
    // Both sides of the counter, so "no money movement" is not merely a permission missing.
    grantRoles('FINANCE_OFFICER', 'CUSTOMER_SERVICE_REP');
    useAccumulationStore.setState({
      deposit: {
        'POL-1': success({
          policyNumber: 'POL-1',
          periods: [
            { periodId: 'p1', seq: 1, principal: money('1000000.00'), termMonths: 3, ratePercent: 3, rateVersionId: 'v1',
              startDate: '2026-10-01', maturityDate: '2027-01-01', status: 'RUNNING', interestPosted: null, closedOn: null },
          ],
          instruction: null,
          interestSoFar: money('3260.87'),
          defaultPayeeRef: '+255700000777',
          awaitingPayee: false,
          termsOffered: [3, 6, 12],
          schedule: {
            principal: money('1000000.00'), termMonths: 3, ratePercent: 3, startDate: '2026-10-01', maturityDate: '2027-01-01',
            interestAtMaturity: money('30000.00'), amountAtMaturity: money('1030000.00'),
            ifClosedEarly: [
              { closedOn: '2026-11-01', interest: money('10108.70'), paidOut: money('1010108.70') },
              { closedOn: '2026-12-01', interest: money('19891.30'), paidOut: money('1019891.30') },
              { closedOn: '2027-01-01', interest: money('30000.00'), paidOut: money('1030000.00') },
            ],
          },
        }),
      },
    });
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.getByText('3 months, 3% for the term')).toBeInTheDocument();
    // The term worked forward (2026-10-09): what it pays at maturity, and if closed early.
    expect(screen.getByText('Paid at maturity')).toBeInTheDocument();
    // Once as the maturity figure, once as the table's last row.
    expect(screen.getAllByText('TZS 1,030,000.00')).toHaveLength(2);
    const early = screen.getByRole('table', { name: 'If closed early' });
    expect(early).toHaveTextContent('TZS 1,010,108.70');
    expect(early).toHaveTextContent('(maturity)');
    expect(screen.getByRole('button', { name: 'Download the deposit schedule as PDF' })).toBeInTheDocument();
    expect(screen.getByText('No instruction: it will be paid out to +255700000777.')).toBeInTheDocument();
    // One payment in, nothing out until maturity: no band repeating the deposit, no "interest credited 0.00" (2026-12-19).
    expect(screen.queryByText('Paid in')).not.toBeInTheDocument();
    expect(screen.queryByText('Interest credited')).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Deposit' })).not.toBeInTheDocument();
    for (const name of ['Withdraw']) {
      expect(screen.queryByRole('button', { name })).not.toBeInTheDocument();
    }
    expect(screen.getByRole('button', { name: 'Propose adjustment' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Record instruction' })).toBeInTheDocument();
  });

  it('offers finance the payee form on a matured deposit waiting for one', () => {
    useAccumulationStore.setState({
      deposit: {
        'POL-1': success({
          policyNumber: 'POL-1',
          periods: [
            { periodId: 'p1', seq: 1, principal: money('1000000.00'), termMonths: 3, ratePercent: 3, rateVersionId: 'v1',
              startDate: '2026-06-01', maturityDate: '2026-09-01', status: 'MATURED', interestPosted: money('30000.00'),
              closedOn: '2026-09-01' },
          ],
          instruction: null,
          interestSoFar: money('0.00'),
          defaultPayeeRef: null,
          awaitingPayee: true,
          termsOffered: [3, 6, 12],
        }),
      },
    });
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.getByRole('button', { name: 'Record payee and pay' })).toBeInTheDocument();
    expect(screen.queryByRole('form', { name: 'At maturity' })).not.toBeInTheDocument();
  });

  it('on a deposit not yet paid says it is waiting for the money, not an empty list of terms', () => {
    useAccumulationStore.setState({
      account: { 'POL-1': success({ ...account, balance: money('0.00'), entries: [] }) },
      deposit: {
        'POL-1': success({
          policyNumber: 'POL-1',
          periods: [],
          instruction: null,
          interestSoFar: money('0.00'),
          defaultPayeeRef: null,
          awaitingPayee: false,
          termsOffered: [3, 6, 12],
        }),
      },
    });
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.getByText('Waiting for the deposit')).toBeInTheDocument();
    expect(screen.queryByText('Nothing on the ledger yet')).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Deposit' })).not.toBeInTheDocument();
  });

  it('offers no money movement on a closed account', () => {
    useAccumulationStore.setState({
      account: { 'POL-1': success({ ...account, status: 'CLOSED', closedReason: 'SURRENDERED', closedOn: '2026-03-01' }) },
    });
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.queryByRole('button', { name: 'Withdraw' })).not.toBeInTheDocument();
  });
});

/** 2026-12-19 savings review, the user: a plan never paid into lapses, "but the policy also can be closed". */
describe('AccountPanel on a plan never paid into', () => {
  const empty = { ...account, balance: money('0.00'), totals: { ...account.totals, paidIn: money('0.00') }, entries: [] };
  const policyIn = (status: string) =>
    usePolicyStore.setState({ detail: { 'POL-1': success({ policyNumber: 'POL-1', status } as unknown as PolicyView) } });
  beforeEach(() => policyIn('ACTIVE'));

  it('offers whoever changes a policy\'s status to close it, confirmed before anything happens', async () => {
    grantAccess('accounts.view', 'policies.status');
    const closeNeverFunded = vi.fn(async () => {});
    useAccumulationStore.setState({ account: { 'POL-1': success(empty) }, closeNeverFunded });
    const user = userEvent.setup();
    render(<AccountPanel policyNumber="POL-1" />);
    await user.click(screen.getByRole('button', { name: 'Close as never paid into' }));
    expect(closeNeverFunded).not.toHaveBeenCalled();
    await user.click(screen.getByRole('button', { name: 'Close account and lapse policy' }));
    expect(closeNeverFunded).toHaveBeenCalledWith('POL-1');
  });

  it('is not offered once money has been in, nor without the permission', () => {
    grantAccess('accounts.view', 'policies.status');
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.queryByRole('button', { name: 'Close as never paid into' })).not.toBeInTheDocument();
  });

  it('is not offered to someone who cannot change a policy\'s status', () => {
    grantAccess('accounts.view');
    useAccumulationStore.setState({ account: { 'POL-1': success(empty) } });
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.queryByRole('button', { name: 'Close as never paid into' })).not.toBeInTheDocument();
  });
});

describe('AccountPanel on a lapsed plan never paid into', () => {
  it('offers no close: only a plan in force closes this way', () => {
    grantAccess('accounts.view', 'policies.status');
    usePolicyStore.setState({ detail: { 'POL-1': success({ policyNumber: 'POL-1', status: 'LAPSED' } as unknown as PolicyView) } });
    useAccumulationStore.setState({ account: { 'POL-1': success({ ...account, balance: money('0.00'), entries: [] }) } });
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.queryByRole('button', { name: 'Close as never paid into' })).not.toBeInTheDocument();
    // Nothing was ever in it, so nothing is offered to come out either.
    expect(screen.queryByRole('button', { name: 'Withdraw' })).not.toBeInTheDocument();
  });
});

/** 2026-12-21 savings review answer 2: a migrated customer's savings come across once, with no fees. */
describe('AccountPanel on a policy brought in from the old system', () => {
  const empty = { ...account, balance: money('0.00'), totals: { ...account.totals, paidIn: money('0.00') }, entries: [] };
  const policyIn = (issuanceBasis: string | null, status = 'ACTIVE') =>
    usePolicyStore.setState({
      detail: { 'POL-1': success({ policyNumber: 'POL-1', status, issuanceBasis } as unknown as PolicyView) },
    });

  it('brings the balance across, confirmed before anything posts', async () => {
    grantAccess('accounts.view', 'policies.issue');
    policyIn('MIGRATION');
    const bringBalanceAcross = vi.fn(async () => {});
    useAccumulationStore.setState({ account: { 'POL-1': success(empty) }, bringBalanceAcross });
    const user = userEvent.setup();
    render(<AccountPanel policyNumber="POL-1" />);
    await user.click(screen.getByRole('button', { name: 'Bring savings across' }));
    // A savings plan takes no start day or rate: those are a fixed deposit's.
    expect(screen.queryByLabelText(/Started on/)).not.toBeInTheDocument();
    await user.type(screen.getByLabelText(/Balance/), '125000');
    await user.type(screen.getByLabelText(/Old record/), 'OLD-77');
    await user.click(screen.getByRole('button', { name: 'Continue' }));
    expect(bringBalanceAcross).not.toHaveBeenCalled();
    await user.click(screen.getByRole('button', { name: /^Bring TZS 125,000\.00 across$/ }));
    expect(bringBalanceAcross).toHaveBeenCalledWith('POL-1', { amount: '125000', oldReference: 'OLD-77' });
  });

  it('is not offered once the savings have come across', () => {
    grantAccess('accounts.view', 'policies.issue');
    policyIn('MIGRATION');
    const brought = { ...account, entries: [{ ...account.entries[0], type: 'OPENING_BALANCE' }] };
    useAccumulationStore.setState({ account: { 'POL-1': success(brought as typeof account) } });
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.queryByRole('button', { name: 'Bring savings across' })).not.toBeInTheDocument();
  });

  it('is not offered on a policy sold here, nor to someone who cannot issue policies', () => {
    grantAccess('accounts.view', 'policies.issue');
    policyIn(null);
    useAccumulationStore.setState({ account: { 'POL-1': success(empty) } });
    const { unmount } = render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.queryByRole('button', { name: 'Bring savings across' })).not.toBeInTheDocument();
    unmount();
    grantAccess('accounts.view');
    policyIn('MIGRATION');
    render(<AccountPanel policyNumber="POL-1" />);
    expect(screen.queryByRole('button', { name: 'Bring savings across' })).not.toBeInTheDocument();
  });
});
