import { useEffect, useState } from 'react';
import { quoteEducation } from '@/api/education';
import type { EducationChoiceView, EducationQuoteRequest, EducationQuoteView } from '@/api/types';
import { toApiError, type ApiError } from '@/lib/apiError';

/**
 * What prices an education plan (education formula cover, 2026-12-17): the customer's options, the plan's term and
 * frequency, the parent's date of birth, and the commission basis.
 *
 * <p>{@code channel} is the case's own rule, so the figure here is the one the proposal is priced on: AGENT when an agent
 * registered the client -- or, for a prospect, when the agent quoting will register them -- otherwise DIRECT.
 */
export interface EducationQuotationInputs {
  productId: string;
  productVersionId: string;
  /** Null while the options are not complete enough to price. */
  choice: EducationChoiceView | null;
  termMonths: string;
  frequency: string;
  dateOfBirth: string | null | undefined;
  commencement: string;
  channel: 'AGENT' | 'DIRECT';
}

export type EducationQuotation =
  | { state: 'incomplete'; missing: string[] }
  | { state: 'loading' }
  | { state: 'quoted'; quote: EducationQuoteView }
  | { state: 'refused'; error: ApiError };

/**
 * An education plan priced by the formula, read from the server as the form changes. Debounced at 400ms, as the funeral
 * quote is. Nothing here computes a figure: every one is the server's.
 */
export function useEducationQuotation(inputs: EducationQuotationInputs): EducationQuotation {
  const { productId, productVersionId, choice, termMonths, frequency, dateOfBirth, commencement, channel } = inputs;

  const term = Number(termMonths);
  const missing: string[] = [];
  if (!choice || !(choice.amount > 0)) missing.push(choice?.mode === 'BUDGET' ? 'the premium they can pay' : 'the education target');
  if (!termMonths || !Number.isInteger(term) || term % 12 !== 0) missing.push('a term in whole years');
  if (!['MONTHLY', 'QUARTERLY', 'ANNUALLY'].includes(frequency)) missing.push('how often the premium is paid');
  if (!dateOfBirth) missing.push("the parent's date of birth");

  const ready = missing.length === 0 && Boolean(productId) && Boolean(productVersionId);
  const request: EducationQuoteRequest | null = ready && choice && dateOfBirth
    ? {
        dateOfBirth,
        ...(commencement ? { asOf: commencement } : {}),
        mode: choice.mode,
        amount: choice.amount,
        termYears: term / 12,
        frequency: frequency as EducationQuoteRequest['frequency'],
        channel,
        ptd: choice.ptd,
        ci: choice.ci,
        inflationPercent: choice.inflationPercent ?? 0,
        payout: choice.payout,
        instalmentYears: choice.instalmentYears ?? null,
        instalmentFrequency: choice.instalmentFrequency ?? null,
      }
    : null;
  // Compared by value: a new object with the same options in it is not a new question.
  const key = request ? `${productId}|${productVersionId}|${JSON.stringify(request)}` : '';

  const [loaded, setLoaded] = useState<{ key: string; quote?: EducationQuoteView; error?: ApiError } | null>(null);

  useEffect(() => {
    if (!key) return undefined;
    let live = true;
    const body = JSON.parse(key.slice(key.indexOf('{'))) as EducationQuoteRequest;
    const timer = setTimeout(() => {
      quoteEducation(productId, productVersionId, body).then(
        (quote) => live && setLoaded({ key, quote }),
        (error: unknown) => live && setLoaded({ key, error: toApiError(error) }),
      );
    }, 400);
    return () => {
      live = false;
      clearTimeout(timer);
    };
  }, [key, productId, productVersionId]);

  if (!ready) return { state: 'incomplete', missing };
  if (!loaded || loaded.key !== key) return { state: 'loading' };
  if (loaded.error !== undefined) return { state: 'refused', error: loaded.error };
  return { state: 'quoted', quote: loaded.quote as EducationQuoteView };
}
