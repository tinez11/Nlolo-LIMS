import { zodResolver } from '@hookform/resolvers/zod';
import { Plus, X } from 'lucide-react';
import { useEffect, useState } from 'react';
import { type FieldErrors, useFieldArray, useForm } from 'react-hook-form';
import { Link } from 'react-router-dom';
import type { CommissionPlanView, FormulaCommissionView, ProductSummary } from '@/api/types';
import { getFormulaCommission } from '@/api/distribution';
import { Field } from '@/components/Field';
import { FormField } from '@/components/FormField';
import { ProductChooser } from '@/components/ProductChooser';
import { StatusBadge } from '@/components/StatusBadge';
import { LoadingBlock } from '@/components/states';
import { Button } from '@/components/ui/button';
import { formatMoney } from '@/lib/money';
import { isInitialLoad } from '@/store/createResourceSlice';
import { selectApplicablePlan, useDistributionStore } from '@/store/distributionStore';
import {
  blankCreateCommissionPlanForm,
  blankFlatRow,
  blankRateRow,
  createCommissionPlanFormSchema,
  PLANNABLE_TIER_TYPES,
  toApiRequest,
  type CreateCommissionPlanFormValues,
  type RuleRowFormValues,
} from './createCommissionPlanForm';
import { Input, Select } from '@/components/ui/input';
import { InlineError } from '@/components/InlineError';
import { VALIDATE_ON_TOUCH } from '@/lib/formTiming';
import { describeRules, ruleValue, tierLabel } from './commissionRules';
import { MoneyInput } from '@/components/ui/money-input';

/**
 * `GET /agents/{agentId}/commission-plan?productId=...` -- resolves the
 * agent's own assigned plan if it has one, else the product's ACTIVE plan.
 * There is no `GET /commission-plans/{id}`, so a plan is readable ONLY
 * through this lookup, never by its own id -- the same "write then no easy
 * read-back" shape as underwriting cases and DRAFT products.
 *
 * A genuine 404 here means no plan applies yet, not an error state -- staff
 * with FINANCE_OFFICER/ADMIN get an inline create form right where the 404
 * showed up, the same "read-attempt-then-create-fallback" idiom
 * ProductDetailPage/CreateProductPage already established for DRAFT products.
 */
export function CommissionPlanPanel({
  agentId,
  products,
  canManage,
}: {
  agentId: string;
  products: ProductSummary[];
  canManage: boolean;
}) {
  const [productId, setProductId] = useState('');
  const loadApplicablePlan = useDistributionStore((s) => s.loadApplicablePlan);
  const plan = useDistributionStore(selectApplicablePlan(agentId, productId));
  const proposed = useDistributionStore((s) => s.proposedPlans);
  const loadProposedPlans = useDistributionStore((s) => s.loadProposedPlans);
  // A plan for this product, or this agent's own rate on it, still waiting for a second person (finding 190).
  const waiting = (proposed.data ?? []).find(
    (p) => p.productId === productId && (p.proposedForAgentId == null || p.proposedForAgentId === agentId),
  );

  useEffect(() => {
    if (productId) void loadApplicablePlan(agentId, productId);
  }, [agentId, productId, loadApplicablePlan]);

  useEffect(() => {
    void loadProposedPlans();
  }, [loadProposedPlans]);

  // An education-formula product (2026-12-18) pays what its premium priced: its own rates, and no plan to set.
  const [formula, setFormula] = useState<{ productId: string; rates: FormulaCommissionView | null } | null>(null);
  useEffect(() => {
    if (!productId) return;
    let live = true;
    getFormulaCommission(productId).then(
      (rates) => { if (live) setFormula({ productId, rates }); },
      () => { if (live) setFormula({ productId, rates: null }); },
    );
    return () => { live = false; };
  }, [productId]);
  const formulaRates = formula?.productId === productId ? formula.rates : null;

  if (productId && formulaRates) {
    return (
      <div className="p-4">
        <FormField label="Product">
          <ProductChooser products={products} value={productId} onChange={(id) => setProductId(id)} />
        </FormField>
        <FormulaRates rates={formulaRates} />
      </div>
    );
  }

  return (
    <div className="p-4">
      <FormField label="Product">
        <ProductChooser products={products} value={productId} onChange={(id) => setProductId(id)} />
      </FormField>

      {productId && isInitialLoad(plan) && <LoadingBlock label="Resolving plan" />}

      {productId && waiting && <WaitingPlan plan={waiting} />}

      {productId && !waiting && plan.status === 'error' && plan.error?.kind === 'notFound' && (
        <div className="mt-3">
          <p className="mb-2 text-xs text-muted-foreground">
            No plan applies to this agent for this product yet.
          </p>
          {canManage && <CreatePlanForm key={productId} agentId={agentId} productId={productId} />}
        </div>
      )}

      {productId && plan.status === 'error' && plan.error && plan.error.kind !== 'notFound' && (
        <p className="mt-3 text-xs text-status-danger-fg">
          {plan.error.detail ?? plan.error.title}
        </p>
      )}

      {plan.data && (
        <div className="mt-3 space-y-2">
          <div className="flex items-center justify-between">
            <span className="text-xs font-medium text-muted-foreground">Active plan</span>
            <StatusBadge kind="commissionPlan" value={plan.data.status} />
          </div>
          <dl>
            {plan.data.rules.map((rule) => (
              <Field key={rule.commissionRuleId} label={tierLabel(rule.tierType)} value={ruleValue(rule)} />
            ))}
          </dl>
        </div>
      )}
    </div>
  );
}

/**
 * An education-formula product's commission: the rates its premium was priced with, paid on every payment. No plan
 * or agent rate can change it, so none is offered.
 */
function FormulaRates({ rates }: { rates: FormulaCommissionView }) {
  const pct = (n: number) => `${n}%`;
  return (
    <div className="mt-3 space-y-2">
      <span className="text-xs font-medium text-muted-foreground">Set by the education formula</span>
      <p className="text-xs text-muted-foreground">
        The agent earns what the premium was priced with, on every payment. No plan or agent rate applies.
      </p>
      <dl>
        <Field label="Savings, year 1" value={pct(rates.savingsFirstYearPercent)} />
        <Field label="Savings, later" value={pct(rates.savingsRenewalPercent)} />
        <Field label="Death cover, year 1" value={pct(rates.protectionFirstYearPercent)} />
        <Field label="Death cover, later" value={pct(rates.protectionRenewalPercent)} />
      </dl>
    </div>
  );
}

/** A proposed plan earns nothing yet: said once, with where it is approved. */
function WaitingPlan({ plan }: { plan: CommissionPlanView }) {
  return (
    <div className="mt-3 rounded-md border border-border p-3">
      <div className="flex items-center justify-between gap-2">
        <span className="text-xs font-medium text-muted-foreground">
          {plan.proposedForAgentId ? "This agent's own rate" : 'New plan'}
        </span>
        <StatusBadge kind="commissionPlan" value={plan.status} />
      </div>
      <p className="mt-1 text-sm">{describeRules(plan)}</p>
      <p className="mt-1 text-xs text-muted-foreground">
        Earns nothing until a second person approves it under{' '}
        <Link to="/staff/commission-plans" className="underline underline-offset-2">Commission plans</Link>.
      </p>
    </div>
  );
}

function CreatePlanForm({ agentId, productId }: { agentId: string; productId: string }) {
  const createCommissionPlan = useDistributionStore((s) => s.createCommissionPlan);
  const resetCreateCommissionPlan = useDistributionStore((s) => s.resetCreateCommissionPlan);
  const creating = useDistributionStore((s) => s.creatingPlan);

  // Same reset-on-mount discipline as every other single-slot mutation
  // resource on this console -- keyed here by remounting whenever the
  // selected product changes (the `key` prop on the call site), not by an
  // effect keyed on productId, since `creatingPlan` is a single global slot
  // shared across every product this panel might switch to.
  useEffect(() => {
    resetCreateCommissionPlan();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const {
    register,
    handleSubmit,
    control,
    watch,
    formState: { errors },
  } = useForm<CreateCommissionPlanFormValues>({
    ...VALIDATE_ON_TOUCH,
    resolver: zodResolver(createCommissionPlanFormSchema),
    defaultValues: blankCreateCommissionPlanForm(productId),
  });
  const { fields, append, remove, update } = useFieldArray({ control, name: 'rules' });

  // eslint-disable-next-line react-hooks/incompatible-library -- see IssuePolicyPage
  const rows = watch('rules');

  async function onSubmit(values: CreateCommissionPlanFormValues) {
    await createCommissionPlan(agentId, toApiRequest(values));
  }

  function setMode(index: number, mode: RuleRowFormValues['mode']) {
    const tierType = rows[index]?.tierType ?? 'FIRST_YEAR';
    update(index, mode === 'rate' ? blankRateRow(tierType) : blankFlatRow(tierType));
  }

  return (
    <form className="space-y-3 rounded-md border border-border p-3" onSubmit={(e) => void handleSubmit(onSubmit)(e)}>
      <p className="text-xs font-medium text-muted-foreground">Propose a plan for this product</p>

      <div className="space-y-2">
        {fields.map((field, index) => {
          const row = rows[index];
          const mode = row?.mode ?? 'rate';
          return (
            <div key={field.id} className="rounded-md border border-border p-2.5">
              <div className="flex items-center gap-2">
                <Select
                  inputSize="sm"
                  {...register(`rules.${index}.tierType`)}
                >
                  {PLANNABLE_TIER_TYPES.map((t) => (
                    <option key={t} value={t}>
                      {t.replace(/_/g, ' ')}
                    </option>
                  ))}
                </Select>
                <Select
                  inputSize="sm"
                  value={mode}
                  onChange={(e) => setMode(index, e.target.value as RuleRowFormValues['mode'])}
                >
                  <option value="rate">Rate</option>
                  <option value="flat">Flat amount</option>
                </Select>
                <Button
                  type="button"
                  size="icon"
                  variant="ghost"
                  aria-label="Remove rule"
                  onClick={() => remove(index)}
                >
                  <X />
                </Button>
              </div>

              {mode === 'rate' ? (
                <>
                  <div className="mt-2 flex items-center gap-2">
                    <Input
                      inputSize="sm" className="w-28" inputMode="decimal" aria-label="Rate, percent of the premium"
                      placeholder="5"
                      {...register(`rules.${index}.rate`)}
                    />
                    <span className="text-sm text-muted-foreground">% of the premium</span>
                  </div>
                  {/* What the typed figure means in money (finding 187): "5" pays 50,000 on a 1,000,000 premium. */}
                  {(() => {
                    const typed = rows?.[index]?.mode === 'rate' ? rows[index].rate.trim() : '';
                    if (!/^\d+(\.\d{1,2})?$/.test(typed) || Number(typed) <= 0 || Number(typed) > 100) return null;
                    // 1,000,000 × p% = p × 10,000 shillings; p has at most two decimals, so whole hundredths × 100.
                    const shillings = Math.round(Number(typed) * 100) * 100;
                    return (
                      <p className="mt-1 text-xs text-muted-foreground">
                        On a TZS 1,000,000.00 premium the agent earns{' '}
                        {formatMoney({ amount: shillings.toFixed(2), currencyCode: 'TZS' })}.
                      </p>
                    );
                  })()}
                </>
              ) : (
                <div className="mt-2 flex gap-2">
                  <MoneyInput
                    inputSize="sm" className="flex-1"
                    placeholder="5000.00"
                    {...register(`rules.${index}.flatAmount`)}
                  />
                  <Input
                    inputSize="sm" className="w-20 uppercase"
                    {...register(`rules.${index}.flatCurrency`)}
                  />
                </div>
              )}

              {ruleError(errors, index) && (
                <p className="mt-1 text-xs text-status-danger-fg">{ruleError(errors, index)}</p>
              )}
            </div>
          );
        })}
      </div>

      <Button
        type="button"
        size="sm"
        variant="ghost"
        className="-ml-2"
        onClick={() => append(blankRateRow('FIRST_YEAR'))}
      >
        <Plus />
        Add rule
      </Button>

      {errors.rules?.root?.message && (
        <p className="text-xs text-status-danger-fg">{errors.rules.root.message}</p>
      )}

      {creating.status === 'error' && creating.error && (
        <InlineError error={creating.error} />
      )}

      <Button type="submit" size="sm" variant="primary" pending={creating.status === 'loading'}>
        Propose plan
      </Button>
    </form>
  );
}

// react-hook-form's FieldErrors does not narrow per-branch on a discriminated
// union nested in a field array -- same limitation ClaimSettlementPanel hits
// at the top level, here one level deeper under `rules.${index}`.
function ruleError(errors: FieldErrors<CreateCommissionPlanFormValues>, index: number): string | undefined {
  const rec = errors.rules as unknown as Record<number, Record<string, { message?: string } | undefined>> | undefined;
  const row = rec?.[index];
  return row?.rate?.message ?? row?.flatAmount?.message ?? row?.flatCurrency?.message;
}
