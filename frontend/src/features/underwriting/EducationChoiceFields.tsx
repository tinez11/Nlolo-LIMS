import { useWatch, type Control, type FieldErrors, type UseFormRegister } from 'react-hook-form';
import type { EducationTermsView } from '@/api/types';
import { FormField } from '@/components/FormField';
import { CheckboxField } from '@/components/ui/checkbox';
import { Input, Select } from '@/components/ui/input';
import { cn } from '@/lib/cn';
import type { OpenCaseFormInput, OpenCaseFormValues } from './openCaseForm';
import { INSTALMENT_FREQUENCY_LABELS } from './useEducationPlan';
import { MoneyInput } from '@/components/ui/money-input';

/** One choice of a pair, drawn as the publish wizard draws its product types. */
function ChoiceCard({
  checked,
  title,
  summary,
  input,
}: {
  checked: boolean;
  title: string;
  summary: string;
  input: React.ReactNode;
}) {
  return (
    <label
      className={cn(
        'flex cursor-pointer gap-3 rounded-lg border p-3 transition-colors hover:bg-hover',
        checked ? 'border-accent bg-selected' : 'border-border',
      )}
    >
      {input}
      <span>
        <span className="block text-sm font-medium">{title}</span>
        <span className="block text-xs text-muted-foreground">{summary}</span>
      </span>
    </label>
  );
}

/**
 * What an education plan is sold (education formula cover, 2026-12-17): what the customer wants -- a target, or what
 * they can pay -- the extra cover, inflation protection, and how the education money is paid. Only the options the
 * version offers are shown. The term and how often the premium is paid are the plan fields above; the figures are the
 * quotation's, priced by the server from exactly these inputs.
 */
export function EducationChoiceFields({
  terms,
  register,
  control,
  errors,
  currency,
}: {
  terms: EducationTermsView;
  register: UseFormRegister<OpenCaseFormInput>;
  control: Control<OpenCaseFormInput, unknown, OpenCaseFormValues>;
  errors: FieldErrors<OpenCaseFormInput>;
  currency: string;
}) {
  const mode = useWatch({ control, name: 'eduMode' });
  const payout = useWatch({ control, name: 'eduPayout' });
  const share = `${terms.immediateBenefitPercent}%`;
  const anyRider = terms.offersPtd || terms.offersCi;

  return (
    <div className="space-y-4 rounded-md border border-border p-3">
      <div>
        <p className="text-xs font-medium text-muted-foreground">Education plan</p>
        <p className="mt-0.5 text-xs text-subtle-foreground">
          If the parent dies, {share} of the target is paid at once, premiums stop, and the education money is still
          paid in full at the end of the term.
        </p>
      </div>

      <fieldset className="space-y-2">
        <legend className="text-xs font-medium text-label">What the customer wants</legend>
        <div role="radiogroup" aria-label="What the customer wants" className="grid gap-2 sm:grid-cols-2">
          <ChoiceCard
            checked={mode === 'TARGET'}
            title="An education target"
            summary="Name the money needed; the premium is worked out."
            input={<input type="radio" value="TARGET" className="mt-1 accent-accent" {...register('eduMode')} />}
          />
          <ChoiceCard
            checked={mode === 'BUDGET'}
            title="What they can pay"
            summary="Name the premium; the target it buys is worked out."
            input={<input type="radio" value="BUDGET" className="mt-1 accent-accent" {...register('eduMode')} />}
          />
        </div>
      </fieldset>

      <FormField
        required
        label={mode === 'BUDGET' ? `Premium they can pay, each time (${currency})` : `Education target (${currency})`}
        // The case's sum assured is this plan's priced target, filled from the live quote and not shown as a box of
        // its own: when it is missing, the plan was not priced, and this is the field that says so.
        error={errors.eduAmount?.message
          ?? (errors.sumAssuredAmount ? 'Not priced yet: the figures appear once every option below is filled in' : undefined)}
      >
        <MoneyInput inputMode="decimal" placeholder={mode === 'BUDGET' ? '500000' : '100000000'} {...register('eduAmount')} />
      </FormField>

      {anyRider && (
        <fieldset className="space-y-1">
          <legend className="text-xs font-medium text-label">Extra cover</legend>
          <p className="text-xs text-subtle-foreground">
            Each also pays {share} of the target at once, and only one event is ever paid.
          </p>
          <div className="flex flex-wrap gap-x-6">
            {terms.offersPtd && <CheckboxField label="Permanent disability" {...register('eduPtd')} />}
            {terms.offersCi && <CheckboxField label="Critical illness" {...register('eduCi')} />}
          </div>
        </fieldset>
      )}

      {terms.offersInflation && (
        <FormField
          label="Inflation protection (% a year)"
          hint="Grows the education money each year while the premium stays the same. Leave empty for none."
          error={errors.eduInflationPercent?.message}
        >
          <Input inputMode="decimal" placeholder="0" className="max-w-32" {...register('eduInflationPercent')} />
        </FormField>
      )}

      {terms.offersInstalments && (
        <fieldset className="space-y-2">
          <legend className="text-xs font-medium text-label">How the education money is paid</legend>
          <div role="radiogroup" aria-label="How the education money is paid" className="grid gap-2 sm:grid-cols-2">
            <ChoiceCard
              checked={payout === 'LUMP_SUM'}
              title="All at once"
              summary="The whole amount at the end of the term."
              input={<input type="radio" value="LUMP_SUM" className="mt-1 accent-accent" {...register('eduPayout')} />}
            />
            <ChoiceCard
              checked={payout === 'INSTALMENTS'}
              title="In instalments"
              summary="Fixed payments from the end of the term, with interest built in."
              input={<input type="radio" value="INSTALMENTS" className="mt-1 accent-accent" {...register('eduPayout')} />}
            />
          </div>
          {payout === 'INSTALMENTS' && (
            <div className="grid gap-3 sm:grid-cols-2">
              <FormField required label="Over how many years" error={errors.eduInstalmentYears?.message}>
                <Input inputMode="numeric" placeholder="4" {...register('eduInstalmentYears')} />
              </FormField>
              <FormField required label="How often" error={errors.eduInstalmentFrequency?.message}>
                <Select {...register('eduInstalmentFrequency')}>
                  <option value="">Choose…</option>
                  {Object.entries(INSTALMENT_FREQUENCY_LABELS).map(([value, label]) => (
                    <option key={value} value={value}>{label}</option>
                  ))}
                </Select>
              </FormField>
            </div>
          )}
        </fieldset>
      )}
    </div>
  );
}
