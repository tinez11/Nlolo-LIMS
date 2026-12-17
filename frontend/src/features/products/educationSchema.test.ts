import { describe, expect, it } from 'vitest';
import { z } from 'zod';
import {
  EDUCATION_FORMULA,
  blankEducationFields,
  educationBenefitRows,
  toEducationRequest,
  validateEducation,
  type EducationFields,
} from './educationSchema';
import {
  blankBenefitRow,
  blankPublishVersionForm,
  maturityRow,
  publishVersionFormSchema,
  toApiRequest,
} from './publishVersionSchema';

/** The education fields plus what validateEducation also reads: the kind and the bounds. */
function valid() {
  return {
    ...blankEducationFields(),
    valueBasis: EDUCATION_FORMULA,
    minEntryAge: '20',
    maxEntryAge: '55',
    minTermMonths: '60',
    maxTermMonths: '240',
  };
}

function messages(values: ReturnType<typeof valid>): string[] {
  const schema = z.any().superRefine((v, ctx) => validateEducation(v, ctx));
  const result = schema.safeParse(values);
  return result.success ? [] : result.error.issues.map((i) => i.message);
}

describe('educationSchema', () => {
  it('starts from the actuary workbook figures, and they are valid', () => {
    const blank = blankEducationFields();
    expect(blank.eduDiscountRate).toBe('9');
    expect(blank.eduImmediateBenefit).toBe('75');
    expect(blank.eduOffersPtd && blank.eduOffersCi && blank.eduOffersInflation && blank.eduOffersInstalments).toBe(true);
    expect(messages(valid())).toEqual([]);
  });

  it('checks nothing on any other kind', () => {
    expect(messages({ ...valid(), valueBasis: 'SCALE', eduDiscountRate: '' })).toEqual([]);
  });

  it('names each out-of-range figure in the server words', () => {
    expect(messages({ ...valid(), eduDiscountRate: '0' })).toContain('The discount rate must be above 0% and at most 50%');
    expect(messages({ ...valid(), eduProfitMargin: '50' })).toContain('The profit margin must be at least 0% and below 50%');
    expect(messages({ ...valid(), eduInitialExpense: '' })).toContain('The set-up cost must be zero or more');
    expect(messages({ ...valid(), eduDeathProbability: '0' })).toContain('The death probability must be above 0% and below 100%');
    expect(messages({ ...valid(), eduPtdProbability: '0' }))
      .toContain('The disability probability must be above 0% and below 100% when disability cover is offered');
    expect(messages({ ...valid(), eduPtdProbability: '0', eduOffersPtd: false })).toEqual([]);
    expect(messages({ ...valid(), eduImmediateBenefit: '101' })).toContain('The immediate benefit must be above 0% and at most 100%');
    expect(messages({ ...valid(), eduInstalmentInterest: 'abc' })).toContain('The instalment interest rate must be between 0% and 50%');
  });

  it('needs entry ages and a term in whole years up to 20', () => {
    expect(messages({ ...valid(), minEntryAge: '' })).toContain('Give the parent’s youngest and oldest entry age');
    expect(messages({ ...valid(), minTermMonths: '66' })).toContain('The term must be set in whole years, up to 20 (12, 24 … 240 months)');
    expect(messages({ ...valid(), maxTermMonths: '252' })).toContain('The term must be set in whole years, up to 20 (12, 24 … 240 months)');
  });

  it('sends the figures as numbers', () => {
    const request = toEducationRequest(blankEducationFields());
    expect(request).toMatchObject({
      discountRatePercent: 9,
      profitMarginPercent: 5,
      initialExpense: 25000,
      monthlyAdminExpense: 3000,
      deathProbabilityPercent: 0.89,
      ptdProbabilityPercent: 0.2,
      ciProbabilityPercent: 0.3,
      immediateBenefitPercent: 75,
      annuityCreditingRatePercent: 7,
      offersPtd: true,
      offersInstalments: true,
    });
  });

  it('pays death, and each offered cover, at the immediate benefit', () => {
    const all = educationBenefitRows(blankEducationFields());
    expect(all).toEqual([
      { benefitType: 'DEATH', calculationMethod: 'PERCENTAGE_OF_SUM_ASSURED', percent: 75 },
      { benefitType: 'DISABILITY', calculationMethod: 'PERCENTAGE_OF_SUM_ASSURED', percent: 75 },
      { benefitType: 'CRITICAL_ILLNESS', calculationMethod: 'PERCENTAGE_OF_SUM_ASSURED', percent: 75 },
    ]);
    const deathOnly: EducationFields = { ...blankEducationFields(), eduOffersPtd: false, eduOffersCi: false, eduImmediateBenefit: '50' };
    expect(educationBenefitRows(deathOnly)).toEqual([
      { benefitType: 'DEATH', calculationMethod: 'PERCENTAGE_OF_SUM_ASSURED', percent: 50 },
    ]);
  });
});

/** A whole publish form for an education-formula version, as the wizard would leave it. */
function formulaForm() {
  return {
    ...blankPublishVersionForm(),
    valueBasis: EDUCATION_FORMULA,
    effectiveDate: '2026-12-17',
    tiraReference: 'TIRA/EDU/1',
    tiraApprovalDate: '2026-12-01',
    minEntryAge: '20',
    maxEntryAge: '55',
    minTermMonths: '60',
    maxTermMonths: '240',
    freeLookDays: '30',
    ratingTable: [],
    // The wizard keeps one hidden row; the request replaces it with the formula's benefits.
    benefitSchedule: [blankBenefitRow()],
  };
}

describe('the publish request of an education-formula version', () => {
  it('sends the assumptions and the fixed benefits, and nothing the formula never reads', () => {
    const parsed = publishVersionFormSchema('EDUCATION_SAVINGS').safeParse(formulaForm());
    expect(parsed.error?.issues ?? []).toEqual([]);
    const request = toApiRequest(parsed.data!, 'EDUCATION_SAVINGS');
    expect(request.education?.immediateBenefitPercent).toBe(75);
    expect(request.ratingTable).toEqual([]);
    expect(request.benefitSchedule?.map((b) => b.benefitType)).toEqual(['DEATH', 'DISABILITY', 'CRITICAL_ILLNESS']);
    expect(request.payoutSchedule).toEqual([{ kind: 'MATURITY', amountBasis: 'PERCENT_OF_SA', amountValue: 100 }]);
    expect(request.payoutTerms?.deathBenefitPremiumPercent).toBeNull();
    expect(request.maxLoanToValuePercent).toBe(0);
    for (const key of ['baseRates', 'cashValue', 'bonus', 'accumulation', 'deposit', 'frequencyLoading']) {
      expect(request).not.toHaveProperty(key);
    }
  });

  it('leaves the education block off every other kind: optional means omitted, never null', () => {
    const parsed = publishVersionFormSchema('EDUCATION_SAVINGS').parse({ ...formulaForm(), valueBasis: 'SCALE',
      maxLoanPercent: '0',
      payoutRows: [{ ...maturityRow(), amountBasis: 'PERCENT_OF_SA', amountValue: '100' }],
      ratingTable: [
        { factorType: 'AGE' as const, band: '', multiplier: 1, ageFrom: '0', ageTo: '120', sumAssuredFrom: '', sumAssuredTo: '' },
        { factorType: 'SUM_ASSURED_BAND' as const, band: 'ALL', multiplier: 1, ageFrom: '', ageTo: '', sumAssuredFrom: '', sumAssuredTo: '' },
      ] });
    expect(toApiRequest(parsed, 'EDUCATION_SAVINGS')).not.toHaveProperty('education');
  });
});
