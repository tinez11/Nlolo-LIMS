import { get, post, put } from '@/lib/http';
import type { ApiError } from '@/lib/apiError';
import type {
  EducationChoiceView,
  EducationQuoteRequest,
  EducationQuoteView,
  EducationTermsView,
  PolicyEducationTermsView,
} from './types';

/**
 * Education formula cover (2026-12-17): a version's assumptions, a live quote of a customer's options, a case's
 * options and today's figures for them, and a policy's terms. A 404 on a read is an answer -- "not an education
 * plan" -- and is normalised to null, as the funeral reads do.
 */

function isNotFound(error: unknown): boolean {
  return typeof error === 'object' && error !== null && (error as ApiError).kind === 'notFound';
}

async function orNull<T>(load: () => Promise<T>): Promise<T | null> {
  try {
    return await load();
  } catch (error) {
    if (isNotFound(error)) return null;
    throw error;
  }
}

const enc = encodeURIComponent;

/** The formula's assumptions and which options the version offers; null for any other version. */
export function getEducationTerms(productId: string, versionId: string): Promise<EducationTermsView | null> {
  return orNull(() => get<EducationTermsView>(`/products/${enc(productId)}/versions/${enc(versionId)}/education`));
}

/** One customer's options priced by the formula. Creates nothing. */
export function quoteEducation(productId: string, versionId: string, body: EducationQuoteRequest): Promise<EducationQuoteView> {
  return post<EducationQuoteView>(`/products/${enc(productId)}/versions/${enc(versionId)}/education-quote`, body);
}

/** A case's options; null when it has none, which is also the answer for every other case. */
export function getEducationChoice(caseId: string): Promise<EducationChoiceView | null> {
  return orNull(() => get<EducationChoiceView>(`/underwriting/cases/${enc(caseId)}/education-choice`));
}

/** Record or replace a case's options before it is decided. */
export function recordEducationChoice(caseId: string, choice: EducationChoiceView): Promise<EducationChoiceView> {
  return put<EducationChoiceView>(`/underwriting/cases/${enc(caseId)}/education-choice`, choice);
}

/** A case's options priced today; null when it has none. */
export function getCaseEducationQuote(caseId: string): Promise<EducationQuoteView | null> {
  return orNull(() => get<EducationQuoteView>(`/underwriting/cases/${enc(caseId)}/education-quote`));
}

/**
 * The parent died during the instalment years, after the plan matured (Step 4): every unpaid instalment goes to the
 * beneficiary. Staff only.
 */
export function recordEducationParentDeath(policyNumber: string, dateOfDeath: string): Promise<PolicyEducationTermsView> {
  return post<PolicyEducationTermsView>(`/policies/${enc(policyNumber)}/education-parent-death`, { dateOfDeath });
}

/** A policy's education terms; null for every policy that is not an education plan. */
export function getPolicyEducationTerms(policyNumber: string): Promise<PolicyEducationTermsView | null> {
  return orNull(() => get<PolicyEducationTermsView>(`/policies/${enc(policyNumber)}/education-terms`));
}
