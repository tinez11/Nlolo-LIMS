import { useEffect, useState } from 'react';
import { getPolicyEducationTerms } from '@/api/education';
import type { PolicyEducationTermsView } from '@/api/types';
import { Field } from '@/components/Field';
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
export function EducationTermsPanel({ policyNumber }: { policyNumber: string }) {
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
        <Field label="Covers" value={words.covers} />
        <Field
          label="Sold"
          value={`${read.channel === 'AGENT' ? 'By an agent' : 'Direct'}${read.mode === 'BUDGET'
            ? `, from a budget of ${tzs(read.amount)} each time` : ''}`}
        />
      </dl>
    </Panel>
  );
}
