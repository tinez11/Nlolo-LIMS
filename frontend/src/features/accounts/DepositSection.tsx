import type { ReactNode } from 'react';
import { can } from '@/auth/access';
import { StaffName } from '@/components/StaffName';
import { zodResolver } from '@hookform/resolvers/zod';
import { useForm, useWatch } from 'react-hook-form';
import type { DepositPeriodView, DepositView } from '@/api/types';
import { Field } from '@/components/Field';
import { FormField } from '@/components/FormField';
import { InlineError } from '@/components/InlineError';
import { DepositScheduleDownload } from '@/features/documents/DepositScheduleDownload';
import { EmptyState } from '@/components/states';
import { Button } from '@/components/ui/button';
import { Select } from '@/components/ui/input';
import { formatDate } from '@/lib/dates';
import { startMutation } from '@/lib/idempotency';
import { formatMoney } from '@/lib/money';
import { useAccumulationStore } from '@/store/accumulationStore';
import { instructionSchema, toInstructionBody, type InstructionValues } from './depositForms';
import { PayoutRouteFields } from '@/features/payments/PayoutRouteFields';
import {
  BLANK_ROUTE,
  payoutRouteSchema,
  routeBody,
  routeWords,
  type PayoutRouteValues,
} from '@/features/payments/payoutRoute';
import { VALIDATE_ON_TOUCH } from '@/lib/formTiming';

type DepositSchedule = NonNullable<DepositView['schedule']>;

/** What the deposit would pay if closed at each month of its term -- interest to that day (2026-10-09). */
function EarlyClosingTable({ schedule }: { schedule: DepositSchedule }) {
  return (
    <div className="overflow-x-auto">
      <table className="w-full text-sm" aria-label="If closed early">
        <caption className="mb-1 text-left text-xs font-medium">If closed early</caption>
        <thead>
          <tr className="text-left text-xs text-muted-foreground">
            <th className="py-1 pr-3 font-medium">Closed on</th>
            <th className="py-1 pr-3 text-right font-medium">Interest earned</th>
            <th className="py-1 text-right font-medium">Paid out</th>
          </tr>
        </thead>
        <tbody className="divide-y divide-border">
          {schedule.ifClosedEarly.map((r) => (
            <tr key={r.closedOn}>
              <td className="py-1.5 pr-3">
                {formatDate(r.closedOn)}{r.closedOn === schedule.maturityDate ? ' (maturity)' : ''}
              </td>
              <td className="py-1.5 pr-3 text-right tabular-nums">{formatMoney(r.interest)}</td>
              <td className="py-1.5 text-right tabular-nums">{formatMoney(r.paidOut)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

const STATUS_LABEL: Record<DepositPeriodView['status'], string> = {
  RUNNING: 'Running',
  MATURED: 'Matured',
  TERMINATED: 'Ended early',
  CANCELLED: 'Cancelled',
};

/**
 * A fixed-term deposit (2026-10-02): the running term and its rate FOR THE TERM, every term before
 * it, and what happens at maturity. Nothing can be added or taken out, so no movement is offered;
 * the panel says so instead of showing buttons the server would refuse.
 */
export function DepositSection({ deposit, isFinance, migrated = false }: {
  deposit: DepositView;
  isFinance: boolean;
  migrated?: boolean;
}) {
  const running = deposit.periods.find((p) => p.status === 'RUNNING');
  // Before the money arrives there is no term at all: the rate, the dates and the interest are
  // all fixed on the day the deposit is credited. Said so, rather than an empty list of terms.
  if (deposit.periods.length === 0) {
    return (
      <EmptyState
        title="Waiting for the deposit"
        description={!migrated
          ? 'Term, rate and interest start the day the deposit is received. Take it with Deposit, at the top of this policy.'
          // Only someone who issues policies is offered the button (the review's catch): anyone else is told who does it.
          : can('policies.issue')
            ? 'This deposit came from the old system. Bring it across below, with the day it started there and its rate.'
            : 'This deposit came from the old system. Whoever issues policies brings it across, with the day it started there and its rate.'}
      />
    );
  }
  return (
    <div className="space-y-4">
      {running && (
        <>
          <dl
            className="grid grid-cols-1 gap-x-6 rounded-md border border-border px-4 py-1 sm:grid-cols-2"
            aria-label="Running term"
          >
            <Field label="Deposit" value={formatMoney(running.principal)} emphasis />
            <Field label="Term" value={`${running.termMonths} months, ${running.ratePercent}% for the term`} />
            <Field label="Started" value={formatDate(running.startDate)} />
            <Field label="Matures" value={formatDate(running.maturityDate)} />
            <Field label="Interest earned so far" value={formatMoney(deposit.interestSoFar)} />
            {deposit.schedule && (
              <>
                <Field label="Interest at maturity" value={formatMoney(deposit.schedule.interestAtMaturity)} />
                <Field label="Paid at maturity" value={formatMoney(deposit.schedule.amountAtMaturity)} emphasis />
              </>
            )}
          </dl>
          <p className="text-xs text-muted-foreground">
            No top-ups or part withdrawals. Surrender closes it early with interest to that day; otherwise it matures on {formatDate(running.maturityDate)}.
          </p>
          {deposit.schedule && <EarlyClosingTable schedule={deposit.schedule} />}
          <DepositScheduleDownload policyNumber={deposit.policyNumber} />
          {/* Instructing what happens at maturity is customer service's (accounts.transact, 2026-10-26). */}
          {can('accounts.transact') ? <MaturityPanel deposit={deposit} /> : <p className="text-sm">{describeInstruction(deposit)}</p>}
        </>
      )}
      {deposit.awaitingPayee &&
        (isFinance ? (
          <PayeePanel policyNumber={deposit.policyNumber} />
        ) : (
          <p className="text-sm">This deposit has matured and waits for finance to record who is paid.</p>
        ))}
      <div>
        <p className="mb-1.5 text-xs font-medium">Terms</p>
        <div className="divide-y divide-border rounded-md border border-border" role="list" aria-label="Deposit terms">
          {deposit.periods.map((p) => (
            <div key={p.periodId} role="listitem" className="flex items-start justify-between gap-3 px-4 py-2.5">
              <div className="min-w-0">
                <span className="text-sm font-medium">
                  Term {p.seq} · {STATUS_LABEL[p.status]}
                </span>
                <p className="text-xs text-muted-foreground">
                  {formatDate(p.startDate)} to {formatDate(p.maturityDate)} · {p.termMonths} months at {p.ratePercent}%
                </p>
              </div>
              <span className="shrink-0 text-right">
                <span className="block text-sm font-medium">{formatMoney(p.principal)}</span>
                {p.interestPosted && (
                  <span className="block text-xs text-muted-foreground">interest {formatMoney(p.interestPosted)}</span>
                )}
              </span>
            </div>
          ))}
        </div>
      </div>
    </div>
  );
}

function describeInstruction(deposit: DepositView): ReactNode {
  const fallback = deposit.defaultPayeeRef ?? 'a payee finance records';
  const current = deposit.instruction;
  if (!current) return `No instruction: it will be paid out to ${fallback}.`;
  return (
    <>
      {current.action === 'REINVEST'
        ? `Reinvest for ${current.termMonths} months`
        : current.payeeRef
          ? `Pay out by ${routeWords(current)}`
          : `Pay out to ${fallback}`}{' '}
      (recorded by <StaffName subject={current.recordedBy} />).
    </>
  );
}

function MaturityPanel({ deposit }: { deposit: DepositView }) {
  const instruct = useAccumulationStore((s) => s.instruct);
  const acting = useAccumulationStore((s) => s.acting[`instruct.${deposit.policyNumber}`]);
  const form = useForm<InstructionValues>({
    ...VALIDATE_ON_TOUCH,
    resolver: zodResolver(instructionSchema),
    defaultValues: { action: 'PAY_OUT', termMonths: '', ...BLANK_ROUTE },
  });
  const action = useWatch({ control: form.control, name: 'action' });
  const errors = form.formState.errors;

  return (
    <form
      className="space-y-3 rounded-md border border-border p-3"
      aria-label="At maturity"
      onSubmit={form.handleSubmit((values) => void instruct(deposit.policyNumber, toInstructionBody(values), startMutation()))}
    >
      <p className="text-xs font-medium text-muted-foreground">At maturity</p>
      <p className="text-sm">{describeInstruction(deposit)}</p>
      <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
        <FormField required label="What should happen" error={errors.action?.message}>
          <Select inputSize="sm" {...form.register('action')}>
            <option value="PAY_OUT">Pay out</option>
            <option value="REINVEST">Reinvest the deposit and its interest</option>
          </Select>
        </FormField>
        {action === 'REINVEST' ? (
          <FormField required label="New term" error={errors.termMonths?.message}>
            <Select inputSize="sm" {...form.register('termMonths')}>
              <option value="">Choose…</option>
              {deposit.termsOffered.map((t) => (
                <option key={t} value={String(t)}>
                  {t} months
                </option>
              ))}
            </Select>
          </FormField>
        ) : null}
      </div>
      {action === 'PAY_OUT' && (
        <PayoutRouteFields form={form} numberHint="Leave it blank to pay the number the deposit came from." />
      )}
      {acting?.status === 'error' && acting.error && <InlineError error={acting.error} />}
      <Button type="submit" size="sm" disabled={acting?.status === 'loading'}>
        Record instruction
      </Button>
    </form>
  );
}

function PayeePanel({ policyNumber }: { policyNumber: string }) {
  const payOut = useAccumulationStore((s) => s.payOutDeposit);
  const acting = useAccumulationStore((s) => s.acting[`depositPayout.${policyNumber}`]);
  const form = useForm<PayoutRouteValues>({ ...VALIDATE_ON_TOUCH, resolver: zodResolver(payoutRouteSchema), defaultValues: BLANK_ROUTE });

  return (
    <form
      className="space-y-3 rounded-md border border-border p-3"
      aria-label="Record payee and pay"
      onSubmit={form.handleSubmit((values) => void payOut(policyNumber, routeBody(values), startMutation()))}
    >
      <p className="text-sm">This deposit has matured and there is no number to pay it to.</p>
      <PayoutRouteFields form={form} />
      {acting?.status === 'error' && acting.error && <InlineError error={acting.error} />}
      {acting?.status === 'success' && (
        <p className="text-xs text-muted-foreground" role="status">
          The payment has been requested. A bank transfer or cheque waits under Payments to make.
        </p>
      )}
      <Button type="submit" size="sm" disabled={acting?.status === 'loading'}>
        Record payee and pay
      </Button>
    </form>
  );
}
