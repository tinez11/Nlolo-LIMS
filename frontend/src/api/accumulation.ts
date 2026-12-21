import type { RouteBody } from '@/features/payments/payoutRoute';
import { get, post } from '@/lib/http';
import type { ApiError } from '@/lib/apiError';
import type { MutationAttempt } from '@/lib/idempotency';
import type {
  AccountView,
  AwaitingPayeeView,
  DepositPeriodView,
  DepositView,
  TermAccountView,
  MaturityInstructionView,
  AdjustmentView,
  ClosingQuoteView,
  RateDeclarationView,
  SavingsQuoteRequest,
  SavingsQuoteView,
  StatementRecordView,
  StatementView,
  TopUpView,
  TransferInView,
  WithdrawalView,
} from './types';

/**
 * Savings accounts (product step 3): the ledger behind an ACCOUNT-basis policy, the money moving on
 * it, its statements, and the rates declared for its product.
 *
 * Every mutation sends the store-minted `Idempotency-Key`, as `api/benefitPayouts.ts` explains: the
 * key belongs to the user intent, so a retry after a timeout cannot become a second withdrawal.
 */

const account = (policyNumber: string) => `/policies/${encodeURIComponent(policyNumber)}/account`;

function isNotFound(error: unknown): boolean {
  return typeof error === 'object' && error !== null && (error as ApiError).kind === 'notFound';
}

/**
 * The account, or null for a policy valued by a cash-value scale -- every policy sold before this
 * step. The 404 is normalised HERE, because "this policy has no account" is an answer, not an error:
 * the policy page uses it to decide whether to show the Account tab at all.
 */
export async function getAccount(policyNumber: string): Promise<AccountView | null> {
  try {
    return await get<AccountView>(account(policyNumber));
  } catch (error) {
    if (isNotFound(error)) return null;
    throw error;
  }
}

/** Closes a plan never paid into and lapses its policy (2026-12-19). Moves no money. */
export function closeNeverFunded(policyNumber: string): Promise<AccountView> {
  return post<AccountView>(`${account(policyNumber)}/close-never-funded`);
}

/**
 * Savings brought across from the old system onto a migrated policy's account, once, with no fees (2026-12-21). A fixed
 * deposit also sends the day it started there and the rate agreed for its term.
 */
export interface BringAcrossBody {
  amount: string;
  oldReference: string;
  depositStartDate?: string;
  depositRatePercent?: string;
}

export function bringBalanceAcross(policyNumber: string, body: BringAcrossBody): Promise<AccountView> {
  return post<AccountView>(`${account(policyNumber)}/bring-across`, body);
}

/** What closing today would pay, before any surrender charge. */
export function getClosingQuote(policyNumber: string): Promise<ClosingQuoteView> {
  return get<ClosingQuoteView>(`${account(policyNumber)}/quote`);
}

export function listWithdrawals(policyNumber: string): Promise<WithdrawalView[]> {
  return get<WithdrawalView[]>(`${account(policyNumber)}/withdrawals`);
}

export function listTopUps(policyNumber: string): Promise<TopUpView[]> {
  return get<TopUpView[]>(`${account(policyNumber)}/top-ups`);
}

export function listTransfersIn(policyNumber: string): Promise<TransferInView[]> {
  return get<TransferInView[]>(`${account(policyNumber)}/transfers-in`);
}

export function listAdjustments(policyNumber: string): Promise<AdjustmentView[]> {
  return get<AdjustmentView[]>(`${account(policyNumber)}/adjustments`);
}

export function getStatement(policyNumber: string, from: string, to: string): Promise<StatementView> {
  return get<StatementView>(`${account(policyNumber)}/statement`, { params: { from, to } });
}

export function listStatements(policyNumber: string): Promise<StatementRecordView[]> {
  return get<StatementRecordView[]>(`${account(policyNumber)}/statements`);
}

/**
 * The endpoint produces application/pdf ONLY, so the request must say it accepts that -- the client's
 * default JSON Accept header is answered with a 406, as credit life's CSV downloads also had to
 * handle.
 */
export function downloadStatementPdf(statementId: string): Promise<Blob> {
  return get<Blob>(`/account-statements/${encodeURIComponent(statementId)}/pdf`, {
    responseType: 'blob',
    headers: { Accept: 'application/pdf' },
  });
}

export interface WithdrawalBody {
  amount: string;
  /** Mobile money: the number. Cheque: the name it is made out to. Absent on a bank transfer. */
  payeeRef?: string;
  method?: 'MOBILE_MONEY' | 'EFT' | 'CHEQUE';
  payeeBank?: string;
  payeeBranch?: string;
  payeeAccountName?: string;
  payeeAccountNumber?: string;
}

export function requestWithdrawal(policyNumber: string, body: WithdrawalBody, attempt: MutationAttempt): Promise<WithdrawalView> {
  return post<WithdrawalView>(`${account(policyNumber)}/withdrawals`, body, { headers: attempt.headers() });
}

/** 202: approved and REQUESTED from the rail, not paid. The screen must say so. */
/** Finance refuses a withdrawal, saying why (2026-10-29). Nothing is posted: the money never left. */
export function rejectWithdrawal(withdrawalId: string, reason: string): Promise<WithdrawalView> {
  return post<WithdrawalView>(`/account-withdrawals/${encodeURIComponent(withdrawalId)}/reject`, { reason });
}

export function approveWithdrawal(withdrawalId: string, attempt: MutationAttempt): Promise<WithdrawalView> {
  return post<WithdrawalView>(`/account-withdrawals/${encodeURIComponent(withdrawalId)}/approve`, undefined, {
    headers: attempt.headers(),
  });
}

/**
 * A mobile-money request to payerRef's phone, or (2026-10-28) money already received by hand: its method, the method's
 * own reference and the day it came -- recorded by one person and credited once payment receipts it.
 */
export interface TopUpBody {
  amount: string;
  payerRef?: string;
  method?: 'MOBILE_MONEY' | 'CASH' | 'BANK_DEPOSIT' | 'CHEQUE' | 'LIPA_NUMBER' | 'TANQR';
  reference?: string;
  receivedOn?: string;
  /** The agent's cash this deposit brings in (2026-11-11): confirming the deposit closes that cash. */
  fieldReceiptId?: string;
}

/** 202: the collection is requested; it is credited only when payment confirms it. */
export function requestTopUp(policyNumber: string, body: TopUpBody, attempt: MutationAttempt): Promise<TopUpView> {
  return post<TopUpView>(`${account(policyNumber)}/top-ups`, body, { headers: attempt.headers() });
}

/** Money already received, recorded and credited by finance alone (2026-10-29: collections.manage). */
export function recordReceivedTopUp(policyNumber: string, body: TopUpBody, attempt: MutationAttempt): Promise<TopUpView> {
  return post<TopUpView>(`${account(policyNumber)}/top-ups/received`, body, { headers: attempt.headers() });
}
export interface AdjustmentBody {
  /** Signed: a correction may take money out as well as put it in. */
  amount: string;
  reason: string;
}

export function proposeAdjustment(policyNumber: string, body: AdjustmentBody, attempt: MutationAttempt): Promise<AdjustmentView> {
  return post<AdjustmentView>(`${account(policyNumber)}/adjustments`, body, { headers: attempt.headers() });
}

export function approveAdjustment(adjustmentId: string, attempt: MutationAttempt): Promise<AdjustmentView> {
  return post<AdjustmentView>(`/account-adjustments/${encodeURIComponent(adjustmentId)}/approve`, undefined, {
    headers: attempt.headers(),
  });
}

export function rejectAdjustment(adjustmentId: string, attempt: MutationAttempt): Promise<AdjustmentView> {
  return post<AdjustmentView>(`/account-adjustments/${encodeURIComponent(adjustmentId)}/reject`, undefined, {
    headers: attempt.headers(),
  });
}

export interface StatementPeriodBody {
  from: string;
  to: string;
}

/** Files the PDF -- or returns the existing filing when nothing has been posted since. */
export function generateStatement(policyNumber: string, body: StatementPeriodBody, attempt: MutationAttempt): Promise<StatementRecordView> {
  return post<StatementRecordView>(`${account(policyNumber)}/statements`, body, { headers: attempt.headers() });
}

/**
 * What a savings product would pay, before any policy exists -- a deposit's maturity, or an account's rate.
 *
 * <p>A term or an amount the grid does not price answers 200 with `refusal` rather than throwing: not pricing is an
 * answer the quotation panel shows, the same way "this deposit runs 3, 6 or 12 months" is.
 */
export function quoteProductSavings(
  productId: string,
  versionId: string,
  body: SavingsQuoteRequest,
): Promise<SavingsQuoteView> {
  return post<SavingsQuoteView>(
    `/products/${encodeURIComponent(productId)}/versions/${encodeURIComponent(versionId)}/savings-quote`,
    body,
  );
}

const rates = (productId: string) => `/products/${encodeURIComponent(productId)}/rate-declarations`;

export function listRates(productId: string): Promise<RateDeclarationView[]> {
  return get<RateDeclarationView[]>(rates(productId));
}

export interface RateDeclarationBody {
  ratePercent: number;
  effectiveFrom: string;
}

export function proposeRate(productId: string, body: RateDeclarationBody, attempt: MutationAttempt): Promise<RateDeclarationView> {
  return post<RateDeclarationView>(rates(productId), body, { headers: attempt.headers() });
}

export function approveRate(declarationId: string, attempt: MutationAttempt): Promise<RateDeclarationView> {
  return post<RateDeclarationView>(`/rate-declarations/${encodeURIComponent(declarationId)}/approve`, undefined, {
    headers: attempt.headers(),
  });
}

export function withdrawRate(declarationId: string, attempt: MutationAttempt): Promise<RateDeclarationView> {
  return post<RateDeclarationView>(`/rate-declarations/${encodeURIComponent(declarationId)}/withdraw`, undefined, {
    headers: attempt.headers(),
  });
}

// ---- Fixed-term deposits (2026-10-02) --------------------------------------------------------

/** The deposit, or null for any account that is not one -- an answer, as getAccount's null is. */
export async function getDeposit(policyNumber: string): Promise<DepositView | null> {
  try {
    return await get<DepositView>(`${account(policyNumber)}/deposit`);
  } catch (error) {
    if (isNotFound(error)) return null;
    throw error;
  }
}

export interface MaturityInstructionBody {
  action: 'REINVEST' | 'PAY_OUT';
  termMonths?: number;
  /** A pay-out's route (2026-10-28); none pays the number the deposit came from. */
  method?: 'MOBILE_MONEY' | 'EFT' | 'CHEQUE';
  payeeRef?: string;
  payeeBank?: string;
  payeeBranch?: string;
  payeeAccountName?: string;
  payeeAccountNumber?: string;
}

/** The client's choice for the end of the running term; a new one supersedes the last. */
export function recordMaturityInstruction(
  policyNumber: string,
  body: MaturityInstructionBody,
  attempt: MutationAttempt,
): Promise<MaturityInstructionView> {
  return post<MaturityInstructionView>(`${account(policyNumber)}/deposit/maturity-instruction`, body, {
    headers: attempt.headers(),
  });
}

/** Finance's: matured deposits with no number to pay them to. */
export function listAwaitingPayee(): Promise<AwaitingPayeeView[]> {
  return get<AwaitingPayeeView[]>('/deposits/awaiting-payee');
}

// ---- Term accounts (2026-10-21) --------------------------------------------------------------

/** The term account, or null for any account that is not one -- an answer, as getDeposit's null is. */
export async function getTermAccount(policyNumber: string): Promise<TermAccountView | null> {
  try {
    return await get<TermAccountView>(`${account(policyNumber)}/term-account`);
  } catch (error) {
    if (isNotFound(error)) return null;
    throw error;
  }
}

/** 202: requested from the rail, not paid. Finance's: a matured term account with nobody to pay. */
export function payOutTermAccount(policyNumber: string, route: RouteBody, attempt: MutationAttempt): Promise<TermAccountView> {
  return post<TermAccountView>(`${account(policyNumber)}/term-account/payout`, route, { headers: attempt.headers() });
}

/** 202: requested from the rail, not paid. The screen must say so. */
export function payOutDeposit(policyNumber: string, route: RouteBody, attempt: MutationAttempt): Promise<DepositPeriodView> {
  return post<DepositPeriodView>(`${account(policyNumber)}/deposit/payout`, route, { headers: attempt.headers() });
}
