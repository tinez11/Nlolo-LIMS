import { useEffect, useState } from 'react';
import { getPolicyClassifications } from '@/api/finaccounting';
import type { PolicyClassificationView, PolicyView } from '@/api/types';
import { Field } from '@/components/Field';
import { bucketLabel, channelLabel, modelLabel, portfolioLabel } from '@/lib/ifrs17';
import { remember, remembered } from '@/lib/remembered';

const BASIS_NOTE: Record<string, string> = {
  REGISTER: "The accounting policy register's model for the portfolio",
  OVERRIDE: "The product version's override, which the register allows",
  OVERRIDE_REFUSED: 'The version asked for a model the register does not allow; the register’s applies',
};

/**
 * A policy's sale and IFRS 17 classification (I2). Every staff member reads how it was sold (channel, branch); only
 * a holder of ifrs17.view -- finance, actuary, management and admin by default, grantable to any role -- reads the
 * accounting: portfolio, cohort, profitability, override, and what finaccounting decided from them (2026-12-19, the
 * user: "finance only, but can be given access"). A vesting pension shows its second classification as a new contract.
 */
export function Ifrs17Classification({ policy, showAccounting }: { policy: PolicyView; showAccounting: boolean }) {
  const policyNumber = policy.policyNumber;
  const [rows, setRows] = useState<PolicyClassificationView[] | null>(() =>
    remembered<PolicyClassificationView[]>(`classifications:${policyNumber}`),
  );

  useEffect(() => {
    if (!showAccounting || !policyNumber) return;
    let live = true;
    getPolicyClassifications(policyNumber)
      .then((r) => live && setRows(remember(`classifications:${policyNumber}`, r)))
      .catch(() => live && setRows([]));
    return () => {
      live = false;
    };
  }, [policyNumber, showAccounting]);

  // One <dl> per block, never a wrapper <div> inside a <dl>: a definition list may hold only its terms and
  // descriptions, and the staff a11y sweep counts anything else as a violation.
  return (
    <>
      <dl className="px-4 pb-2">
        {showAccounting && (
          <>
            <Field label="Portfolio" value={portfolioLabel(policy.portfolioCode)} />
            <Field label="Cohort" value={policy.cohortYear ?? '—'} />
            <Field label="Expected profitability" value={bucketLabel(policy.profitabilityBucket)} />
            <Field
              label="Model override"
              value={policy.measurementModelOverride ? modelLabel(policy.measurementModelOverride) : 'None'}
            />
          </>
        )}
        <Field label="Sales channel" value={channelLabel(policy.salesChannel)} />
        <Field label="Branch" value={policy.branchCode ?? '—'} />
        {showAccounting && rows?.length === 0 && (
          <Field label="Group of contracts" value="Not classified yet" />
        )}
      </dl>
      {showAccounting &&
        rows?.map((c) => (
          <dl key={c.reason} className="mx-4 mb-2 border-t border-border pt-2">
            <Field
              label={c.reason === 'VESTING' ? 'Group from vesting' : 'Group of contracts'}
              value={<span className="font-mono">{c.groupKey}</span>}
            />
            <Field
              label="Measurement model"
              value={modelLabel(c.measurementModel)}
              note={BASIS_NOTE[c.modelBasis] ?? c.modelBasis}
            />
            <Field label="Register version" value={c.registerVersion} />
          </dl>
        ))}
    </>
  );
}
