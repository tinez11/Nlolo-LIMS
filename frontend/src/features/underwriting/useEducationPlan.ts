import { useEffect, useState } from 'react';
import { useWatch, type Control } from 'react-hook-form';
import { getEducationTerms } from '@/api/education';
import type { EducationChoiceView, EducationTermsView } from '@/api/types';
import { toEducationChoice, type OpenCaseFormInput, type OpenCaseFormValues } from './openCaseForm';

/** How often an education instalment is paid, in the words a parent would use. */
export const INSTALMENT_FREQUENCY_LABELS: Record<string, string> = {
  ANNUAL: 'Once a year',
  SEMI_ANNUAL: 'Twice a year',
  QUARTERLY: 'Every quarter',
  MONTHLY: 'Every month',
};

/** The options in words, as an underwriter or a policy page reads them. Shared by the case and the policy. */
export function describeEducationChoice(choice: {
  ptd: boolean;
  ci: boolean;
  inflationPercent?: number | null | undefined;
  payout: string;
  instalmentYears?: number | null | undefined;
  instalmentFrequency?: string | null | undefined;
}) {
  const covers = ['Death', choice.ptd ? 'permanent disability' : null, choice.ci ? 'critical illness' : null]
    .filter(Boolean).join(', ');
  const inflation = Number(choice.inflationPercent ?? 0);
  return {
    covers,
    inflation: inflation > 0 ? `${inflation}% a year` : 'None',
    payout: choice.payout === 'INSTALMENTS'
      ? `In instalments over ${choice.instalmentYears} ${choice.instalmentYears === 1 ? 'year' : 'years'}, `
        + `${(INSTALMENT_FREQUENCY_LABELS[choice.instalmentFrequency ?? ''] ?? '').toLowerCase()}`
      : 'All at once at the end of the term',
  };
}

/**
 * An education-formula version's terms (education formula cover, 2026-12-17), or null for any other version. The plan
 * is filed as an endowment like a rated one, so only an endowment's version is asked; keyed by the version read, so an
 * answer for a product since changed is never used.
 */
export function useEducationTerms(productId: string, productVersionId: string, portfolioCode: string | null | undefined):
  EducationTermsView | null {
  const asked = portfolioCode === 'END' && Boolean(productId) && Boolean(productVersionId);
  const [read, setRead] = useState<{ versionId: string; terms: EducationTermsView | null } | null>(null);
  useEffect(() => {
    if (!asked) return undefined;
    let live = true;
    getEducationTerms(productId, productVersionId).then(
      (terms) => { if (live) setRead({ versionId: productVersionId, terms }); },
      () => { if (live) setRead({ versionId: productVersionId, terms: null }); },
    );
    return () => { live = false; };
  }, [asked, productId, productVersionId]);
  return asked && read?.versionId === productVersionId ? read.terms : null;
}

/**
 * The options as typed, once they are complete enough to price -- an amount, and with instalments their years and how
 * often -- else null. Half-typed instalment terms are not a choice yet: priced as asked, or not at all.
 */
export function useEducationChoice(control: Control<OpenCaseFormInput, unknown, OpenCaseFormValues>, active: boolean):
  EducationChoiceView | null {
  const [eduMode, eduAmount, eduPtd, eduCi, eduInflationPercent, eduPayout, eduInstalmentYears, eduInstalmentFrequency] =
    useWatch({
      control,
      name: ['eduMode', 'eduAmount', 'eduPtd', 'eduCi', 'eduInflationPercent', 'eduPayout', 'eduInstalmentYears',
        'eduInstalmentFrequency'],
    });
  if (!active || !(Number(eduAmount) > 0)) return null;
  const choice = toEducationChoice({
    eduMode, eduAmount, eduPtd, eduCi, eduInflationPercent, eduPayout, eduInstalmentYears, eduInstalmentFrequency,
  });
  if (Number.isNaN(choice.inflationPercent ?? 0)) return null;
  if (choice.payout === 'INSTALMENTS'
    && !(Number.isInteger(choice.instalmentYears) && (choice.instalmentYears ?? 0) > 0 && choice.instalmentFrequency)) {
    return null;
  }
  return choice;
}

/**
 * The commission basis the case will be priced on (the server's rule): a named agent of record, or a client an agent
 * registered, is an agent's sale; otherwise direct. For a prospect, the agent quoting will register them.
 */
export function educationChannel(agentNamed: boolean, registeredByAgent: boolean): 'AGENT' | 'DIRECT' {
  return agentNamed || registeredByAgent ? 'AGENT' : 'DIRECT';
}
