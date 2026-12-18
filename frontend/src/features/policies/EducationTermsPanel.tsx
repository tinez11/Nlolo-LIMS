import { useEffect, useState } from 'react';
import { getPolicyEducationTerms, recordEducationParentDeath } from '@/api/education';
import type { PolicyEducationTermsView } from '@/api/types';
import { ConfirmAct } from '@/components/ConfirmAct';
import { DatePicker } from '@/components/DatePicker';
import { Field } from '@/components/Field';
import { FormField } from '@/components/FormField';
import { InlineError } from '@/components/InlineError';
import { Button } from '@/components/ui/button';
import { toApiError, type ApiError } from '@/lib/apiError';
import { Panel } from '@/components/Panel';
import { formatMoney } from '@/lib/money';
import { formatDate } from '@/lib/dates';
import { describeEducationChoice } from '@/features/underwriting/useEducationPlan';

const tzs = (amount: number) => formatMoney({ amount: amount.toFixed(2), currencyCode: 'TZS' });

/**
 * An education plan's terms on its policy (education formula cover, 2026-12-17): what the customer chose and what the
 * formula fixed at issue -- the target, the money at the end of the term, what a claim pays at once, and how the money
 * is paid. Read on its own; a policy that is not an education plan has none, and the panel does not appear.
 */
export function EducationTermsPanel({ policyNumber, matured = false, canRecordDeath = false }: {
  policyNumber: string;
  /** The policy has matured: an instalment plan is then in its instalment years (Step 4). */
  matured?: boolean;
  /** Staff who service policies may record the parent's death in the instalment years. */
  canRecordDeath?: boolean;
}) {
  const [terms, setTerms] = useState<{ policyNumber: string; terms: PolicyEducationTermsView | null } | null>(null);
  useEffect(() => {
    let live = true;
    getPolicyEducationTerms(policyNumber).then(
      (t) => { if (live) setTerms({ policyNumber, terms: t }); },
      () => { if (live) setTerms({ policyNumber, terms: null }); },
    );
    return () => { live = false; };
  }, [policyNumber]);

  const read = terms?.policyNumber === policyNumber ? terms.terms : null;
  if (!read) return null;
  const words = describeEducationChoice(read);
  const instalments = read.instalmentAmount != null && read.instalmentCount > 0;

  return (
    <Panel title="Education plan">
      <dl className="px-4 pb-4">
        <Field label="Education target" value={tzs(read.originalSumAssured)} />
        <Field
          label="At the end of the term"
          value={read.maturityFund !== read.originalSumAssured
            ? `${tzs(read.maturityFund)}, with inflation protection of ${words.inflation}`
            : tzs(read.maturityFund)}
        />
        <Field
          label="Paid out"
          value={instalments
            ? `${read.instalmentCount} instalments of ${tzs(read.instalmentAmount as number)} (${words.payout.toLowerCase()})`
            : words.payout}
        />
        {read.eventDate ? (
          <Field
            label="Claim paid"
            value={`${tzs(read.immediateBenefit)}, for an event on ${formatDate(read.eventDate)}`}
            note="Premiums stopped and the other covers ended. The education money is still paid at the end of the term."
          />
        ) : (
          <Field label="Paid at once on a claim" value={`${tzs(read.immediateBenefit)}, and premiums stop`} />
        )}
        {/* The instalment years (Step 4): the server's own count of what is still to pay. */}
        {instalments && read.payoutsRemaining != null && (
          <Field
            label="Instalments"
            value={read.payoutsRemaining === 0
              ? `All ${read.instalmentCount} paid${read.payoutsEndedOn ? `, the last on ${formatDate(read.payoutsEndedOn)}` : ''}`
              : `${read.payoutsRemaining} of ${read.instalmentCount} still to pay`}
          />
        )}
        {read.parentDiedOn && (
          <Field
            label="Parent died"
            value={formatDate(read.parentDiedOn)}
            note="Every unpaid instalment goes to the beneficiary named on the policy."
          />
        )}
        <Field label="Covers" value={words.covers} />
        <Field
          label="Sold"
          value={`${read.channel === 'AGENT' ? 'By an agent' : 'Direct'}${read.mode === 'BUDGET'
            ? `, from a budget of ${tzs(read.amount)} each time` : ''}`}
        />
      </dl>
      {canRecordDeath && matured && instalments && !read.parentDiedOn && read.payoutsRemaining !== 0 && (
        <RecordParentDeath policyNumber={policyNumber} onRecorded={(t) => setTerms({ policyNumber, terms: t })} />
      )}
    </Panel>
  );
}

/**
 * The parent died after the plan matured, while instalments are still paid (Step 4): no claim is possible then, so the
 * death is recorded here and every unpaid instalment goes to the beneficiary. One date, confirmed before it is sent.
 */
function RecordParentDeath({ policyNumber, onRecorded }: {
  policyNumber: string;
  onRecorded: (terms: PolicyEducationTermsView) => void;
}) {
  const [open, setOpen] = useState(false);
  const [date, setDate] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<ApiError | null>(null);

  if (!open) {
    return (
      <div className="border-t border-border px-4 py-3">
        <Button type="button" variant="outline" size="sm" onClick={() => setOpen(true)}>Record the parent&apos;s death</Button>
      </div>
    );
  }
  return (
    <div className="border-t border-border px-4 py-3">
      <ConfirmAct
        heading="Record the parent's death?"
        consequence="Every instalment not yet paid will go to the beneficiary named on the policy, on their own number."
        reversal="This cannot be undone here. Check the death certificate before you confirm."
        confirmLabel="Record the death"
        busy={busy}
        confirmDisabled={!date}
        onConfirm={() => {
          setBusy(true);
          setError(null);
          recordEducationParentDeath(policyNumber, date).then(
            (t) => { setBusy(false); setOpen(false); onRecorded(t); },
            (e: unknown) => { setBusy(false); setError(toApiError(e)); },
          );
        }}
        onCancel={() => { setOpen(false); setError(null); }}
      >
        <FormField required label="Date of death">
          <DatePicker value={date || null} onChange={(iso) => setDate(iso ?? '')} disabled={{ after: new Date() }} />
        </FormField>
        {error && <InlineError error={error} />}
      </ConfirmAct>
    </div>
  );
}
