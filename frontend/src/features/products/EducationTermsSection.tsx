import { useWatch, type Control, type FieldErrors, type UseFormRegister } from 'react-hook-form';
import { FormField } from '@/components/FormField';
import { CheckboxField } from '@/components/ui/checkbox';
import { Input } from '@/components/ui/input';
import { MoneyInput } from '@/components/ui/money-input';
import type { EducationFields } from './educationSchema';
import type { PublishVersionFormInput, PublishVersionFormValues } from './publishVersionSchema';
import { Section } from './StepSection';

type Field = keyof EducationFields;

/**
 * What an education-formula version pays, shown rather than chosen (credit life's arrangement): the publish request
 * builds these rows from the Pricing step, so the benefits can never disagree with the price. Free-look stays asked.
 */
export function EducationPays({
  register,
  control,
  errors,
}: {
  register: UseFormRegister<PublishVersionFormInput>;
  control: Control<PublishVersionFormInput, unknown, PublishVersionFormValues>;
  errors: FieldErrors<PublishVersionFormInput>;
}) {
  const percent = useWatch({ control, name: 'eduImmediateBenefit' }) || '…';
  const offersPtd = useWatch({ control, name: 'eduOffersPtd' });
  const offersCi = useWatch({ control, name: 'eduOffersCi' });
  const offersInstalments = useWatch({ control, name: 'eduOffersInstalments' });
  const events = ['Death', ...(offersPtd ? ['Disability'] : []), ...(offersCi ? ['Critical illness'] : [])];

  return (
    <>
      <Section
        title="Benefits"
        hint="Set by the Pricing step. Only the first event pays; premiums then stop and the education money is still paid."
      >
        <dl className="divide-y divide-border rounded-lg border border-border">
          {events.map((event) => (
            <div key={event} className="flex justify-between gap-4 px-3 py-2 text-sm">
              <dt>{event}</dt>
              <dd className="text-muted-foreground">{percent}% of the education target, at once</dd>
            </div>
          ))}
          <div className="flex justify-between gap-4 px-3 py-2 text-sm">
            <dt>At maturity</dt>
            <dd className="text-muted-foreground">
              The education money{offersInstalments ? ', at once or in instalments' : ''}
            </dd>
          </div>
        </dl>
      </Section>
      <Section title="Free-look" hint="Days the customer may cancel and get premiums back.">
        <div className="grid grid-cols-2 gap-3">
          <FormField required label="Free-look days" error={errors.freeLookDays?.message}>
            <Input type="number" min={1} max={365} {...register('freeLookDays')} />
          </FormField>
        </div>
      </Section>
    </>
  );
}

/**
 * An education-formula version's assumptions (BUMACO education cover, 2026-12-17): the actuary's workbook, entered once
 * on the version so every quote prices from it. Prefilled with the workbook's figures, which are test figures until the
 * actuary confirms them. Three parts, in the order an actuary reads the workbook: what money costs, what can happen to
 * the parent, and who is paid what. Every field renders its own error, in EducationBasisValidator's words.
 */
export function EducationTermsSection({
  register,
  control,
  errors,
}: {
  register: UseFormRegister<PublishVersionFormInput>;
  control: Control<PublishVersionFormInput, unknown, PublishVersionFormValues>;
  errors: FieldErrors<PublishVersionFormInput>;
}) {
  const offersPtd = useWatch({ control, name: 'eduOffersPtd' });
  const offersCi = useWatch({ control, name: 'eduOffersCi' });
  const offersInstalments = useWatch({ control, name: 'eduOffersInstalments' });

  // A money figure gets the thousands commas; a percentage stays as typed.
  const field = (name: Field, label: string, hint?: string, money = false) => (
    <FormField required label={label} hint={hint} error={errors[name]?.message}>
      {money ? <MoneyInput {...register(name)} /> : <Input inputMode="decimal" {...register(name)} />}
    </FormField>
  );

  return (
    <>
      <Section
        title="Money and expenses"
        hint="The figures from the actuary's pricing workbook. Change one only when the actuary gives a new one."
        tip="The premium is worked out from these for every customer: no rate table is needed. Customers already insured keep the figures they bought on."
      >
        <div className="grid grid-cols-2 gap-3">
          {field('eduDiscountRate', 'Interest rate %', 'What the money is assumed to earn each year.')}
          {field('eduProfitMargin', 'Profit margin %', 'Kept from each premium.')}
          {field('eduInitialExpense', 'Set-up cost', 'Once, when the policy starts.', true)}
          {field('eduMonthlyAdmin', 'Admin cost a month', undefined, true)}
          {field('eduExpenseInflation', 'Cost growth % a year', 'How fast the admin cost rises.')}
          {field('eduCollection', 'Collection cost %', 'Of each premium collected.')}
        </div>
      </Section>

      <Section
        title="Risk and benefits"
        hint="The yearly chance of each event, and what is paid when one happens."
        tip="Only the first event pays. After it, premiums stop and the full education money is still paid at maturity."
      >
        <div className="grid grid-cols-2 gap-3">
          {field('eduDeathProbability', 'Death chance % a year', 'The chance a parent dies in a year.')}
          {field('eduImmediateBenefit', 'Paid on an event %', 'Of the education target, paid at once.')}
          <div className="col-span-2 space-y-2">
            <CheckboxField label="Offer disability cover" {...register('eduOffersPtd')} />
            {offersPtd && (
              <div className="grid grid-cols-2 gap-3">
                {field('eduPtdProbability', 'Disability chance % a year', 'Permanent total disability.')}
              </div>
            )}
          </div>
          <div className="col-span-2 space-y-2">
            <CheckboxField label="Offer critical illness cover" {...register('eduOffersCi')} />
            {offersCi && (
              <div className="grid grid-cols-2 gap-3">
                {field('eduCiProbability', 'Critical illness chance % a year')}
              </div>
            )}
          </div>
          {field('eduCapitalAllowance', 'Capital allowance % a year', 'Of the education target.')}
        </div>
      </Section>

      <Section
        title="Commission and payout"
        hint="An agent's commission; a direct sale pays none. Each customer chooses their cover and payout from what is offered here."
      >
        <div className="grid grid-cols-2 gap-3">
          {field('eduSavingsCommissionFirst', 'Savings commission, first year %')}
          {field('eduSavingsCommissionRenewal', 'Savings commission, later years %')}
          {field('eduProtectionCommissionFirst', 'Protection commission, first year %')}
          {field('eduProtectionCommissionRenewal', 'Protection commission, later years %')}
          <div className="col-span-2">
            <CheckboxField label="Offer inflation protection" {...register('eduOffersInflation')} />
          </div>
          <div className="col-span-2 space-y-2">
            <CheckboxField label="Offer payment in instalments" {...register('eduOffersInstalments')} />
            {offersInstalments && (
              <div className="grid grid-cols-2 gap-3">
                {field('eduInstalmentInterest', 'Instalment interest % a year', 'Added to the money not yet paid out.')}
              </div>
            )}
          </div>
        </div>
      </Section>
    </>
  );
}
