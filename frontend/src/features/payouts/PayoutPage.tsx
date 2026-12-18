import { zodResolver } from '@hookform/resolvers/zod';
import { useEffect, useState } from 'react';
import { useForm } from 'react-hook-form';
import { Link, useParams } from 'react-router-dom';
import { useAuth } from 'react-oidc-context';
import { getParty } from '@/api/party';
import { getPolicy } from '@/api/policies';
import type { PayoutInstalmentView, PayoutKind, ProofOfLifeMethod } from '@/api/types';
import { readIdentity } from '@/auth/claims';
import { ConfirmAct } from '@/components/ConfirmAct';
import { Field } from '@/components/Field';
import { LoanRepaidField } from '@/features/policies/LoanRepaidField';
import { FormField } from '@/components/FormField';
import { GatePanel } from '@/components/GatePanel';
import { InlineError } from '@/components/InlineError';
import { PageHeader } from '@/components/PageHeader';
import { Panel } from '@/components/Panel';
import { StatusBadge } from '@/components/StatusBadge';
import { ErrorPanel, LoadingBlock } from '@/components/states';
import { Button } from '@/components/ui/button';
import { Input, Select } from '@/components/ui/input';
import { approveGates, retryGates, reviewGates } from '@/gates/payoutGates';
import { formatDate } from '@/lib/dates';
import { startMutation } from '@/lib/idempotency';
import { formatMoney } from '@/lib/money';
import { isInitialLoad } from '@/store/createResourceSlice';
import { useBenefitPayoutStore } from '@/store/benefitPayoutStore';
import {
  blankPayoutReview,
  needsProofOfLife as needsProofOfLifeFor,
  payoutReviewSchema,
  PROOF_OF_LIFE_METHODS,
  type PayoutReviewValues,
} from './payoutReviewForm';
import { VALIDATE_ON_TOUCH } from '@/lib/formTiming';
import { useReturnCrumbs } from '@/lib/returnCrumbs';
import { StaffName } from '@/components/StaffName';

const BREADCRUMB = [{ label: 'Benefits due', to: '/staff/payouts' }];

/** `BenefitPayoutApiImpl.suspendStream`'s own wording, matched so the one clearable hold is
 *  distinguished from an arrears hold nobody here can clear. */
const PROOF_OVERDUE = 'Proof of life is overdue';

const KIND_LABEL: Record<PayoutKind, string> = {
  SURVIVAL: 'Survival benefit',
  MATURITY: 'Maturity',
  INCOME: 'Income',
  RETURN_OF_PREMIUM: 'Premium return',
  ANNUITY: 'Annuity income',
  COMMUTATION: 'Pension lump sum',
};

/**
 * One payout, and the two signatures that get it paid.
 *
 * Both halves are here rather than in a drawer because both move real money: a reviewer confirms
 * where it goes and that the person is alive, and a DIFFERENT person releases it. The page exists
 * so the second person has something to read before signing.
 */
export function PayoutPage() {
  const { instalmentId = '' } = useParams();
  // Back to the list it was opened from -- Approvals, Payments -- when it was (2026-10-27).
  const crumbs = useReturnCrumbs(BREADCRUMB);
  const detail = useBenefitPayoutStore((s) => s.instalment[instalmentId]);
  const load = useBenefitPayoutStore((s) => s.loadInstalment);

  useEffect(() => {
    if (instalmentId) void load(instalmentId);
  }, [instalmentId, load]);

  if (!detail || isInitialLoad(detail)) return <LoadingBlock label="Loading payout" />;

  if (detail.data === null && detail.status === 'error' && detail.error) {
    return (
      <>
        {/* The bar renders on the error path too, so a record that fails to load keeps its
            heading and its way out. */}
        <PageHeader breadcrumb={crumbs} title="Payout" />
        <div className="px-6 pt-6">
          <ErrorPanel error={detail.error} onRetry={() => void load(instalmentId)} />
        </div>
      </>
    );
  }

  const payout = detail.data;
  if (!payout) return null;

  return (
    <>
      <PageHeader
        breadcrumb={crumbs}
        title={KIND_LABEL[payout.kind]}
        description={
          <Link to={`/staff/policies/${encodeURIComponent(payout.policyNumber)}`} className="font-mono text-xs underline underline-offset-2">
            {payout.policyNumber}
          </Link>
        }
      />

      <div className="grid gap-5 px-6 pb-8 lg:grid-cols-[minmax(0,1fr)_320px]">
        <div className="space-y-5">
          <PayoutActions payout={payout} />
        </div>

        <Panel title="This payout">
          <dl className="px-4 pb-2">
            <Field label="Status" value={<StatusBadge kind="payoutInstalment" value={payout.status} />} />
            <Field label="Due" value={formatDate(payout.dueDate)} />
            <Field
              label="Payable now"
              value={payout.currentAmount ? formatMoney(payout.currentAmount) : 'Valued when due'}
            />
            {payout.restatementReason && (
              <Field
                label="As contracted"
                value={formatMoney(payout.originalAmount)}
                note={payout.restatementReason}
              />
            )}
            {/* Set at approval (product step 5): the rail is paid the net, and the tax goes to 2230. */}
            {payout.grossAmount && payout.netAmount && (
              <>
                <Field label="Gross" value={formatMoney(payout.grossAmount)} />
                <Field
                  label="Tax withheld"
                  value={payout.withheldAmount ? formatMoney(payout.withheldAmount) : '—'}
                />
                <Field label="Net paid" value={formatMoney(payout.netAmount)} emphasis />
              </>
            )}
            {/* A maturity repays the policy's loans first (2026-11-07, E7). */}
            {payout.kind === 'MATURITY' && <LoanRepaidField payout="MATURITY" payoutRef={payout.instalmentId} />}
            {payout.statusReason && <Field label="Why" value={payout.statusReason} />}
            <Field label="Payee" value={payout.payeeRef ?? '—'}
              {...(payout.paysBeneficiary ? { note: 'The beneficiary named on the policy: the parent has died' } : {})} />
            <Field label="Reviewed by" value={<StaffName subject={payout.reviewedBy} />} />
            <Field label="Approved by" value={<StaffName subject={payout.approvedBy} />} />
            <Field label="Payment attempts" value={payout.attempts} />
          </dl>
        </Panel>
      </div>
    </>
  );
}

function PayoutActions({ payout }: { payout: PayoutInstalmentView }) {
  const auth = useAuth();
  const identity = readIdentity(auth.user?.access_token);
  const viewerSubject = identity?.subject ?? undefined;

  // An income instalment held because the proof-of-life clock ran out is the one hold a person can
  // actually clear from here: the control that replaces the second signature on a payment run is
  // that clock, so reviving the stream is the work. An ARREARS hold is not clearable here --
  // somebody has to pay the premium.
  if (payout.status === 'ON_HOLD' && payout.streamId && payout.statusReason === PROOF_OVERDUE) {
    return <ProofOfLifeAction payout={payout} streamId={payout.streamId} />;
  }
  if (payout.status === 'DUE' || payout.status === 'ON_HOLD') {
    return <ReviewAction payout={payout} />;
  }
  if (payout.status === 'REVIEWED') {
    return <ApproveAction payout={payout} viewerSubject={viewerSubject} />;
  }
  if (payout.status === 'FAILED' || payout.status === 'IN_DOUBT') {
    return <RetryAction payout={payout} />;
  }
  return (
    <Panel title="Nothing to do">
      <p className="px-4 py-3 text-sm text-muted-foreground">
        {payout.status === 'APPROVED'
          ? 'The payment has been requested from the provider. This page shows PAID once the provider confirms it.'
          : `This payout is ${payout.status.toLowerCase().replace(/_/g, ' ')}. Nothing further is needed here.`}
      </p>
    </Panel>
  );
}

function ReviewAction({ payout }: { payout: PayoutInstalmentView }) {
  const review = useBenefitPayoutStore((s) => s.review);
  const acting = useBenefitPayoutStore((s) => s.acting[payout.instalmentId]);
  const gates = reviewGates(payout);
  const refused = gates.some((g) => !g.ok && g.hard);
  // The server's own answer, so the form asks exactly when review will insist.
  const needsProofOfLife = needsProofOfLifeFor(payout);

  const form = useForm<PayoutReviewValues>({
    ...VALIDATE_ON_TOUCH,
    resolver: zodResolver(payoutReviewSchema(needsProofOfLife)),
    defaultValues: blankPayoutReview(),
  });

  // The client's number on record, offered first (finding 36, 2026-11-12): the reviewer confirms it or types another.
  // Not on a beneficiary's payout (an education plan's maturity after the parent's death, 2026-12-17): the client on
  // record is the parent who died, and their number is the one this payout must not go to.
  const [onRecord, setOnRecord] = useState<string | null>(null);
  useEffect(() => {
    if (payout.paysBeneficiary) return undefined;
    let live = true;
    getPolicy(payout.policyNumber)
      .then((policy) => (policy.policyholderPartyId ? getParty(policy.policyholderPartyId) : null))
      .then((party) => {
        const phone = party?.phoneNumber ?? null;
        if (!live || !phone) return;
        setOnRecord(phone);
        if (!form.getValues('payeeRef')) form.setValue('payeeRef', phone);
      })
      .catch(() => undefined);
    return () => { live = false; };
  }, [payout.policyNumber, payout.paysBeneficiary, form]);

  const onSubmit = form.handleSubmit((values) => {
    void review(
      payout.instalmentId,
      {
        payeeRef: values.payeeRef.trim(),
        // '' is the "none chosen" sentinel the select uses; the wire wants null.
        proofOfLifeMethod: values.proofOfLifeMethod === '' ? null : (values.proofOfLifeMethod as ProofOfLifeMethod),
        proofOfLifeDocumentId: null,
      },
      startMutation(),
    );
  });

  return (
    <Panel title="Review this payout" subtitle="A second person releases it.">
      <div className="space-y-3 px-4 py-3">
        <GatePanel gates={gates} title="Before reviewing" />
        {acting?.status === 'error' && acting.error && <InlineError error={acting.error} />}
        {payout.paysBeneficiary && (
          <p className="text-sm">
            The parent has died: pay this to the beneficiary named on the policy, on their own number.{' '}
            <Link to={`/staff/policies/${encodeURIComponent(payout.policyNumber)}?tab=beneficiaries`}
              className="underline underline-offset-2">
              See the beneficiaries
            </Link>
          </p>
        )}
        <form onSubmit={onSubmit} className="space-y-3">
          <FormField required
            label={payout.paysBeneficiary ? "The beneficiary's mobile money number" : 'Mobile money number it is paid to'}
            error={form.formState.errors.payeeRef?.message}>
            <Input
              {...form.register('payeeRef')}
              inputMode="tel"
              placeholder="0712 345 678"
              disabled={refused}
            />
          </FormField>
          {onRecord && (
            <p className="-mt-1 text-xs text-muted-foreground">The client&apos;s number on record is {onRecord}.</p>
          )}
          {needsProofOfLife && (
            <FormField required
              label="How was the life assured confirmed alive?"
              error={form.formState.errors.proofOfLifeMethod?.message}
            >
              <Select {...form.register('proofOfLifeMethod')} disabled={refused}>
                <option value="">Choose a method</option>
                {PROOF_OF_LIFE_METHODS.map((method) => (
                  <option key={method.value} value={method.value}>
                    {method.label}
                  </option>
                ))}
              </Select>
            </FormField>
          )}
          <Button type="submit" size="sm" disabled={refused || acting?.status === 'loading'}>
            Review
          </Button>
        </form>
      </div>
    </Panel>
  );
}

function ApproveAction({
  payout,
  viewerSubject,
}: {
  payout: PayoutInstalmentView;
  viewerSubject: string | undefined;
}) {
  const approve = useBenefitPayoutStore((s) => s.approve);
  const acting = useBenefitPayoutStore((s) => s.acting[payout.instalmentId]);
  const [armed, setArmed] = useState(false);
  const gates = approveGates(payout, viewerSubject);
  const refused = gates.some((g) => !g.ok && g.hard);

  return (
    <Panel title="Approve this payout" subtitle="This is the point at which money leaves.">
      <div className="space-y-3 px-4 py-3">
        <GatePanel gates={gates} title="Before approving" />
        {acting?.status === 'error' && acting.error && <InlineError error={acting.error} />}
        {armed ? (
          <ConfirmAct
            heading="Approve this payout?"
            consequence={
              <>
                {formatMoney(payout.currentAmount)}, less any tax an approved withholding rule takes,
                is requested from the payment provider and sent to <strong>{payout.payeeRef}</strong>.
              </>
            }
            /* The rail has no cancel. Once the disbursement is accepted the only remedy is to
               recover the money from whoever received it. */
            reversal="Nothing here recalls it. A payout sent to the wrong destination is recovered by asking for it back."
            confirmLabel="Approve and pay"
            busy={acting?.status === 'loading'}
            onConfirm={() => {
              void approve(payout.instalmentId, startMutation());
              setArmed(false);
            }}
            onCancel={() => setArmed(false)}
          />
        ) : (
          <Button size="sm" disabled={refused} onClick={() => setArmed(true)}>
            Approve
          </Button>
        )}
      </div>
    </Panel>
  );
}

/**
 * Fresh proof that the life assured is alive, which revives a suspended income stream.
 *
 * Releases the instalments the overdue proof held -- but NOT one held because the premiums are
 * behind, which the server decides and this panel says plainly rather than implying the hold is
 * gone.
 */
function ProofOfLifeAction({
  payout,
  streamId,
}: {
  payout: PayoutInstalmentView;
  streamId: string;
}) {
  const proveLife = useBenefitPayoutStore((s) => s.proveLife);
  const acting = useBenefitPayoutStore((s) => s.acting[streamId]);
  const [method, setMethod] = useState<'' | ProofOfLifeMethod>('');

  return (
    <Panel
      title="Proof of life is overdue"
      subtitle="This stream is suspended until someone confirms the life assured is alive"
    >
      <div className="space-y-3 px-4 py-3">
        {acting?.status === 'error' && acting.error && <InlineError error={acting.error} />}
        <FormField required label="How was the life assured confirmed alive?">
          <Select
            value={method}
            onChange={(event) => setMethod(event.target.value as '' | ProofOfLifeMethod)}
          >
            <option value="">Choose a method</option>
            {PROOF_OF_LIFE_METHODS.map((option) => (
              <option key={option.value} value={option.value}>
                {option.label}
              </option>
            ))}
          </Select>
        </FormField>
        <Button
          size="sm"
          disabled={method === '' || acting?.status === 'loading'}
          onClick={() => {
            if (method === '') return;
            void proveLife(
              streamId,
              payout.policyNumber,
              { proofOfLifeMethod: method, proofOfLifeDocumentId: null },
              startMutation(),
            );
          }}
        >
          Record proof of life
        </Button>
        <p className="text-xs text-muted-foreground">
          Releases what the overdue proof held. A payout held for unpaid premiums stays held.
        </p>
      </div>
    </Panel>
  );
}

function RetryAction({ payout }: { payout: PayoutInstalmentView }) {
  const retry = useBenefitPayoutStore((s) => s.retry);
  const acting = useBenefitPayoutStore((s) => s.acting[payout.instalmentId]);
  const [armed, setArmed] = useState(false);
  const gates = retryGates(payout);
  const refused = gates.some((g) => !g.ok && g.hard);

  return (
    <Panel title="The payment did not go through">
      <div className="space-y-3 px-4 py-3">
        <GatePanel gates={gates} title="Before trying again" />
        {acting?.status === 'error' && acting.error && <InlineError error={acting.error} />}
        {armed ? (
          <ConfirmAct
            heading="Try this payment again?"
            consequence={
              <>
                {formatMoney(payout.currentAmount)} is requested again, to{' '}
                <strong>{payout.payeeRef}</strong>. The approval already given stands.
              </>
            }
            reversal="Nothing here recalls it if it succeeds this time."
            confirmLabel="Try again"
            busy={acting?.status === 'loading'}
            onConfirm={() => {
              void retry(payout.instalmentId, startMutation());
              setArmed(false);
            }}
            onCancel={() => setArmed(false)}
          />
        ) : (
          <Button size="sm" disabled={refused} onClick={() => setArmed(true)}>
            Try again
          </Button>
        )}
      </div>
    </Panel>
  );
}
