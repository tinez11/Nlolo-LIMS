import { useCallback, useEffect, useState } from 'react';
import { useForm, type FieldErrors, type Resolver } from 'react-hook-form';
import { zodResolver } from '@hookform/resolvers/zod';
import { getCaseEducationQuote, getEducationChoice, recordEducationChoice } from '@/api/education';
import type { EducationChoiceView, EducationQuoteView, UnderwritingCaseView } from '@/api/types';
import { Field } from '@/components/Field';
import { InlineError } from '@/components/InlineError';
import { Panel } from '@/components/Panel';
import { Button } from '@/components/ui/button';
import { toApiError, type ApiError } from '@/lib/apiError';
import { formatMoney } from '@/lib/money';
import { VALIDATE_ON_TOUCH } from '@/lib/formTiming';
import { selectProductSnapshot, useProductStore } from '@/store/productStore';
import { EducationChoiceFields } from './EducationChoiceFields';
import {
  blankOpenCaseForm,
  openCaseFormSchema,
  toEducationChoice,
  type OpenCaseFormInput,
  type OpenCaseFormValues,
} from './openCaseForm';
import { describeEducationChoice, useEducationTerms } from './useEducationPlan';

const tzs = (amount: number) => formatMoney({ amount: amount.toFixed(2), currencyCode: 'TZS' });

const fullResolver = zodResolver(openCaseFormSchema);
/** The open-case schema, keeping only what it says about the education options. */
const educationOnly: Resolver<OpenCaseFormInput, unknown, OpenCaseFormValues> = async (values, context, options) => {
  const result = await fullResolver(values, context, options);
  const errors = Object.fromEntries(Object.entries(result.errors).filter(([field]) => field.startsWith('edu')));
  return Object.keys(errors).length > 0
    ? { values: {}, errors: errors as FieldErrors<OpenCaseFormInput> }
    : { values: values as unknown as OpenCaseFormValues, errors: {} };
};

/**
 * An education case's options and today's figures for them (education formula cover, 2026-12-17). Read on its own,
 * as the funeral application is: a 404 means this is not an education case, and the panel does not appear. While the
 * case is undecided, whoever may propose can change the options; the server re-prices and refuses, in words, options
 * that no longer price the target the case was opened at.
 */
export function EducationChoicePanel({ view, canChange }: { view: UnderwritingCaseView; canChange: boolean }) {
  const caseId = view.caseId ?? '';
  const [choice, setChoice] = useState<EducationChoiceView | null>(null);
  const [quote, setQuote] = useState<{ quote?: EducationQuoteView | null; error?: ApiError } | null>(null);
  const [editing, setEditing] = useState(false);
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState<ApiError | null>(null);

  const reload = useCallback(() => {
    if (!caseId) return () => undefined;
    let live = true;
    getEducationChoice(caseId).then((c) => {
      if (!live) return;
      setChoice(c);
      if (c) {
        getCaseEducationQuote(caseId).then(
          (q) => { if (live) setQuote({ quote: q }); },
          (e: unknown) => { if (live) setQuote({ error: toApiError(e) }); },
        );
      }
    }, () => undefined);
    return () => { live = false; };
  }, [caseId]);
  useEffect(() => reload(), [reload]);

  // The options the product offers, from its version (the case view names the product; the store resolves the version,
  // as the case page's own quotation does).
  const productId = view.productId ?? '';
  const loadSnapshot = useProductStore((s) => s.loadSnapshot);
  const snapshot = useProductStore(selectProductSnapshot(productId));
  useEffect(() => {
    if (choice && productId) void loadSnapshot(productId);
  }, [choice, productId, loadSnapshot]);
  const terms = useEducationTerms(productId, snapshot.data?.productVersionId ?? '', choice ? 'END' : null);
  // The open-case schema's education rules, and only those: the case's other fields are not edited here.
  const { register, control, reset, handleSubmit, formState: { errors } } = useForm<
    OpenCaseFormInput,
    unknown,
    OpenCaseFormValues
  >({ ...VALIDATE_ON_TOUCH, resolver: educationOnly });

  if (!choice) return null;
  const words = describeEducationChoice(choice);
  const priced = quote?.quote ?? null;

  function startEditing(current: EducationChoiceView) {
    // Only the education fields are edited; the rest of the schema is satisfied by the case's own term and frequency.
    reset({
      ...blankOpenCaseForm(),
      isEducation: true,
      requestedTermMonths: view.requestedTermMonths != null ? String(view.requestedTermMonths) : '',
      premiumFrequency: (view.premiumFrequency ?? '') as OpenCaseFormInput['premiumFrequency'],
      eduMode: current.mode,
      eduAmount: String(current.amount),
      eduPtd: current.ptd,
      eduCi: current.ci,
      eduInflationPercent: Number(current.inflationPercent ?? 0) > 0 ? String(current.inflationPercent) : '',
      eduPayout: current.payout,
      eduInstalmentYears: current.instalmentYears != null ? String(current.instalmentYears) : '',
      eduInstalmentFrequency: current.instalmentFrequency ?? '',
    });
    setSaveError(null);
    setEditing(true);
  }

  async function save(values: OpenCaseFormValues) {
    setSaving(true);
    setSaveError(null);
    try {
      await recordEducationChoice(caseId, toEducationChoice(values));
      setEditing(false);
      setQuote(null);
      reload();
    } catch (e) {
      setSaveError(toApiError(e));
    } finally {
      setSaving(false);
    }
  }

  return (
    <Panel
      title="Education plan"
      actions={canChange && !editing && terms ? (
        <Button type="button" variant="outline" size="sm" onClick={() => startEditing(choice)}>Change</Button>
      ) : undefined}
    >
      {editing && terms ? (
        <form className="space-y-3 px-4 pb-4" onSubmit={(e) => void handleSubmit(save)(e)}>
          <EducationChoiceFields terms={terms} register={register} control={control} errors={errors}
            currency={view.sumAssured?.currencyCode ?? 'TZS'} />
          <p className="text-xs text-muted-foreground">
            The case stays at its target of {view.sumAssured ? formatMoney(view.sumAssured) : '—'}: options that price a
            different target are refused. To change the target, amend the case&apos;s terms.
          </p>
          {saveError && <InlineError error={saveError} lead="These options were not saved:" />}
          <div className="flex gap-2">
            <Button type="submit" variant="primary" disabled={saving}>{saving ? 'Saving…' : 'Save options'}</Button>
            <Button type="button" variant="ghost" onClick={() => setEditing(false)} disabled={saving}>Cancel</Button>
          </div>
        </form>
      ) : (
        <>
          <dl className="px-4 pb-2">
            <Field label="Asked for" value={choice.mode === 'BUDGET'
              ? `What they can pay: ${tzs(choice.amount)} each time`
              : `An education target of ${tzs(choice.amount)}`} />
            <Field label="Covers" value={words.covers} />
            <Field label="Inflation protection" value={words.inflation} />
            <Field label="Education money paid" value={words.payout} />
          </dl>
          <div className="border-t border-border px-4 pt-3 pb-4">
            <p className="text-xs font-medium text-muted-foreground">Priced today</p>
            {quote?.error ? (
              <div className="mt-2">
                <InlineError sticky error={quote.error} lead="These options no longer price:" />
              </div>
            ) : !priced ? (
              <p className="mt-1 text-xs text-muted-foreground">Pricing…</p>
            ) : (
              <dl className="mt-1">
                <Field label="Premium each time" value={tzs(priced.premium)} />
                <Field label="Education target" value={tzs(priced.originalSumAssured)} />
                {priced.maturityFund !== priced.originalSumAssured && (
                  <Field label="At the end of the term" value={tzs(priced.maturityFund)} />
                )}
                {priced.instalmentAmount !== null && priced.instalmentCount > 0 && (
                  <Field label="Instalments" value={`${priced.instalmentCount} × ${tzs(priced.instalmentAmount)}`} />
                )}
                <Field label="Paid at once on a claim" value={tzs(priced.immediateBenefit)} />
              </dl>
            )}
          </div>
        </>
      )}
    </Panel>
  );
}
