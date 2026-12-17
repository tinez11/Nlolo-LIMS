import { z } from 'zod';
import type { ProductVersionSpec } from '@/api/types';

/**
 * An education-formula version's assumptions as the publish form holds them (BUMACO education cover, 2026-12-17), and
 * the rules of `EducationBasisValidator` the console can check before sending, in its words. The figures start at the
 * actuary's workbook values (test figures; the actuary confirms them before sale). Every rate is a percent.
 */

/** The form-only value basis that marks this kind; the server is sent an `education` block, never this word. */
export const EDUCATION_FORMULA = 'EDUCATION_FORMULA';

export const educationFieldsShape = {
  eduDiscountRate: z.string().trim(),
  eduProfitMargin: z.string().trim(),
  eduInitialExpense: z.string().trim(),
  eduMonthlyAdmin: z.string().trim(),
  eduExpenseInflation: z.string().trim(),
  eduCollection: z.string().trim(),
  eduDeathProbability: z.string().trim(),
  eduPtdProbability: z.string().trim(),
  eduCiProbability: z.string().trim(),
  eduImmediateBenefit: z.string().trim(),
  eduCapitalAllowance: z.string().trim(),
  eduSavingsCommissionFirst: z.string().trim(),
  eduSavingsCommissionRenewal: z.string().trim(),
  eduProtectionCommissionFirst: z.string().trim(),
  eduProtectionCommissionRenewal: z.string().trim(),
  eduInstalmentInterest: z.string().trim(),
  eduOffersPtd: z.boolean(),
  eduOffersCi: z.boolean(),
  eduOffersInflation: z.boolean(),
  eduOffersInstalments: z.boolean(),
};

export interface EducationFields {
  eduDiscountRate: string;
  eduProfitMargin: string;
  eduInitialExpense: string;
  eduMonthlyAdmin: string;
  eduExpenseInflation: string;
  eduCollection: string;
  eduDeathProbability: string;
  eduPtdProbability: string;
  eduCiProbability: string;
  eduImmediateBenefit: string;
  eduCapitalAllowance: string;
  eduSavingsCommissionFirst: string;
  eduSavingsCommissionRenewal: string;
  eduProtectionCommissionFirst: string;
  eduProtectionCommissionRenewal: string;
  eduInstalmentInterest: string;
  eduOffersPtd: boolean;
  eduOffersCi: boolean;
  eduOffersInflation: boolean;
  eduOffersInstalments: boolean;
}

/** The workbook's provisional figures (Assumptions tab), which staff edit. */
export function blankEducationFields(): EducationFields {
  return {
    eduDiscountRate: '9',
    eduProfitMargin: '5',
    eduInitialExpense: '25000',
    eduMonthlyAdmin: '3000',
    eduExpenseInflation: '5',
    eduCollection: '1',
    eduDeathProbability: '0.89',
    eduPtdProbability: '0.2',
    eduCiProbability: '0.3',
    eduImmediateBenefit: '75',
    eduCapitalAllowance: '0.1',
    eduSavingsCommissionFirst: '2',
    eduSavingsCommissionRenewal: '0.5',
    eduProtectionCommissionFirst: '15',
    eduProtectionCommissionRenewal: '5',
    eduInstalmentInterest: '7',
    eduOffersPtd: true,
    eduOffersCi: true,
    eduOffersInflation: true,
    eduOffersInstalments: true,
  };
}

interface ValidatedValues extends EducationFields {
  valueBasis: string;
  minEntryAge: string;
  maxEntryAge: string;
  minTermMonths: string;
  maxTermMonths: string;
}

const NUMBER = /^\d+(\.\d+)?$/;

/** EducationBasisValidator's range and bounds rules, message for message. Silent on every other kind. */
export function validateEducation(v: ValidatedValues, ctx: z.RefinementCtx) {
  if (v.valueBasis !== EDUCATION_FORMULA) return;
  const issue = (path: string, message: string) => ctx.addIssue({ code: 'custom', path: [path], message });
  const range = (path: keyof EducationFields, zeroAllowed: boolean, max: number, maxAllowed: boolean, message: string) => {
    const raw = v[path] as string;
    const n = Number(raw);
    const bad = !NUMBER.test(raw)
      || (zeroAllowed ? n < 0 : n <= 0)
      || (maxAllowed ? n > max : n >= max);
    if (bad) issue(path, message);
  };
  const atLeastZero = (path: keyof EducationFields, message: string) => {
    if (!NUMBER.test(v[path] as string)) issue(path, message);
  };

  range('eduDiscountRate', false, 50, true, 'The discount rate must be above 0% and at most 50%');
  range('eduProfitMargin', true, 50, false, 'The profit margin must be at least 0% and below 50%');
  atLeastZero('eduInitialExpense', 'The set-up cost must be zero or more');
  atLeastZero('eduMonthlyAdmin', 'The monthly admin cost must be zero or more');
  range('eduExpenseInflation', true, 100, true, 'The yearly cost growth must be between 0% and 100%');
  range('eduCollection', true, 100, true, 'The collection cost must be between 0% and 100%');
  range('eduDeathProbability', false, 100, false, 'The death probability must be above 0% and below 100%');
  range('eduPtdProbability', !v.eduOffersPtd, 100, false, v.eduOffersPtd
    ? 'The disability probability must be above 0% and below 100% when disability cover is offered'
    : 'The disability probability must be at least 0% and below 100%');
  range('eduCiProbability', !v.eduOffersCi, 100, false, v.eduOffersCi
    ? 'The critical illness probability must be above 0% and below 100% when critical illness cover is offered'
    : 'The critical illness probability must be at least 0% and below 100%');
  range('eduImmediateBenefit', false, 100, true, 'The immediate benefit must be above 0% and at most 100%');
  range('eduSavingsCommissionFirst', true, 100, true, 'The first-year savings commission must be between 0% and 100%');
  range('eduSavingsCommissionRenewal', true, 100, true, 'The renewal savings commission must be between 0% and 100%');
  range('eduProtectionCommissionFirst', true, 100, true, 'The first-year protection commission must be between 0% and 100%');
  range('eduProtectionCommissionRenewal', true, 100, true, 'The renewal protection commission must be between 0% and 100%');
  range('eduCapitalAllowance', true, 100, true, 'The capital allowance must be between 0% and 100%');
  range('eduInstalmentInterest', true, 50, true, 'The instalment interest rate must be between 0% and 50%');

  if (v.minEntryAge === '' || v.maxEntryAge === '') {
    issue(v.minEntryAge === '' ? 'minEntryAge' : 'maxEntryAge', 'Give the parent’s youngest and oldest entry age');
  }
  const wholeYears = (raw: string) => /^\d+$/.test(raw) && Number(raw) >= 12 && Number(raw) <= 240 && Number(raw) % 12 === 0;
  const termMessage = 'The term must be set in whole years, up to 20 (12, 24 … 240 months)';
  if (!wholeYears(v.minTermMonths)) issue('minTermMonths', termMessage);
  else if (!wholeYears(v.maxTermMonths)) issue('maxTermMonths', termMessage);
}

export function toEducationRequest(v: EducationFields): NonNullable<ProductVersionSpec['education']> {
  return {
    discountRatePercent: Number(v.eduDiscountRate),
    profitMarginPercent: Number(v.eduProfitMargin),
    initialExpense: Number(v.eduInitialExpense),
    monthlyAdminExpense: Number(v.eduMonthlyAdmin),
    expenseInflationPercent: Number(v.eduExpenseInflation),
    collectionExpensePercent: Number(v.eduCollection),
    deathProbabilityPercent: Number(v.eduDeathProbability),
    ptdProbabilityPercent: Number(v.eduPtdProbability),
    ciProbabilityPercent: Number(v.eduCiProbability),
    immediateBenefitPercent: Number(v.eduImmediateBenefit),
    savingsCommissionFirstYearPercent: Number(v.eduSavingsCommissionFirst),
    savingsCommissionRenewalPercent: Number(v.eduSavingsCommissionRenewal),
    protectionCommissionFirstYearPercent: Number(v.eduProtectionCommissionFirst),
    protectionCommissionRenewalPercent: Number(v.eduProtectionCommissionRenewal),
    capitalAllowancePercent: Number(v.eduCapitalAllowance),
    annuityCreditingRatePercent: Number(v.eduInstalmentInterest),
    offersPtd: v.eduOffersPtd,
    offersCi: v.eduOffersCi,
    offersInflation: v.eduOffersInflation,
    offersInstalments: v.eduOffersInstalments,
  };
}

/**
 * What an education-formula version pays on an insured event: death, and disability or critical illness when offered,
 * each at the immediate-benefit percent of the target. Built from the assumptions, never chosen -- the server refuses
 * any other shape -- so the form cannot disagree with the price.
 */
export function educationBenefitRows(v: EducationFields): ProductVersionSpec['benefitSchedule'] {
  const percent = Number(v.eduImmediateBenefit);
  const types: ('DEATH' | 'DISABILITY' | 'CRITICAL_ILLNESS')[] = [
    'DEATH',
    ...(v.eduOffersPtd ? (['DISABILITY'] as const) : []),
    ...(v.eduOffersCi ? (['CRITICAL_ILLNESS'] as const) : []),
  ];
  return types.map((benefitType) => ({ benefitType, calculationMethod: 'PERCENTAGE_OF_SUM_ASSURED' as const, percent }));
}
