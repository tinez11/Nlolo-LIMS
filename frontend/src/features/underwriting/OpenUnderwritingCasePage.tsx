import { AccountChargePicker } from '@/features/products/AccountChargePicker';
import { Plus } from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { useFieldArray, useForm, Controller } from 'react-hook-form';
import { zodResolver } from '@hookform/resolvers/zod';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { PageHeader } from '@/components/PageHeader';
import { DatePicker } from '@/components/DatePicker';
import { PartyPicker } from '@/components/PartyPicker';
import { ProductChooser } from '@/components/ProductChooser';
import { PartyName } from '@/components/PartyName';
import { AgentPicker } from '@/components/AgentPicker';
import { BranchSelect } from '@/components/BranchSelect';
import { CHANNEL_LABEL } from '@/lib/ifrs17';
import { Button } from '@/components/ui/button';
import { FormField, RequiredNote } from '@/components/FormField';
import { FormLayout } from '@/components/FormLayout';
import { isSingleLifeProduct, PREMIUM_FREQUENCIES, PREMIUM_FREQUENCY_LABELS } from '@/api/types';
import { BeneficiaryRow } from '@/features/policies/BeneficiaryRow';
import { blankBeneficiaryRow } from '@/features/policies/beneficiaryForm';
import { isInitialLoad } from '@/store/createResourceSlice';
import { selectProductSnapshot, useProductStore } from '@/store/productStore';
import { selectParty, usePartyStore } from '@/store/partyStore';
import { useUnderwritingStore } from '@/store/underwritingStore';
import {
  blankOpenCaseForm,
  openCaseFormSchema,
  toApiRequest,
  type OpenCaseFormInput,
  type OpenCaseFormValues,
} from './openCaseForm';
import { Input, Select } from '@/components/ui/input';
import { InlineError } from '@/components/InlineError';
import { AnnuityPurchaseFields } from '@/features/annuities/AnnuityPurchaseFields';
import { useAnnuityTerms } from '@/features/annuities/useAnnuityTerms';
import { addYears, formatDate, formatMonths } from '@/lib/dates';
import { getFuneralTerms } from '@/api/funeral';
import type { FuneralTermsView } from '@/api/types';
import { FuneralLivesFields } from './FuneralLivesFields';
import { QuotationPreview } from './QuotationPreview';
import type { QuoteState } from './pricingBasis';
import { getUnitLinkedTerms } from '@/api/unitlinked';
import type { UnitLinkedTermsView } from '@/api/types';
import { useTermAccountTerms } from './useTermAccountTerms';
import { UnitLinkedChoiceFields } from './UnitLinkedChoiceFields';
import { EducationChoiceFields } from './EducationChoiceFields';
import { educationChannel, useEducationChoice, useEducationTerms } from './useEducationPlan';
import type { EducationQuoteView } from '@/api/types';
import { VALIDATE_ON_TOUCH } from '@/lib/formTiming';
import { UnsavedGuard } from '@/components/UnsavedGuard';
import { MoneyInput } from '@/components/ui/money-input';

/**
 * `POST /underwriting/cases` -- the only entry point onto this domain that
 * exists server-side. `GET /underwriting/cases` (the Underwriting queue) is now
 * a real browse-back path, but a policy's own `underwritingCaseId` still never
 * round-trips back out through `GET /policies` (confirmed: the actual wire DTO,
 * `PolicyResponseDto`, omits it entirely, and so does the OpenAPI spec's
 * `PolicyView` response schema -- only the internal, same-named domain record
 * carries it). So this page's own success response is still the fastest way to
 * this id, even though it is no longer the only one.
 */
export function OpenUnderwritingCasePage() {
  const navigate = useNavigate();
  // `?applicant=` -- the client record's "New case" arrives with its client already chosen. A
  // default, not a lock: the picker shows the name and can still be changed.
  const [searchParams] = useSearchParams();
  const presetApplicant = searchParams.get('applicant') ?? '';

  const openCase = useUnderwritingStore((s) => s.openCase);
  const resetOpenCase = useUnderwritingStore((s) => s.resetOpenCase);
  const opening = useUnderwritingStore((s) => s.opening);

  const products = useProductStore((s) => s.list);
  const loadProducts = useProductStore((s) => s.loadList);
  const loadSnapshot = useProductStore((s) => s.loadSnapshot);

  // Same reset-on-mount discipline as every other single-slot mutation resource
  // on this console: `opening` outlives this page's own mount/unmount, so a
  // previous visit's rejection would otherwise resurface immediately.
  useEffect(() => {
    resetOpenCase();
    void loadProducts();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const {
    register,
    handleSubmit,
    watch,
    setValue,
    getValues,
    control,
    formState: { errors, isDirty, isSubmitting },
  } = useForm<OpenCaseFormInput, unknown, OpenCaseFormValues>({
    ...VALIDATE_ON_TOUCH,
    resolver: zodResolver(openCaseFormSchema),
    defaultValues: { ...blankOpenCaseForm(), applicantPartyId: presetApplicant },
  });
  const {
    fields: beneficiaryFields,
    append: appendBeneficiary,
    remove: removeBeneficiary,
  } = useFieldArray({ control, name: 'beneficiaries' });

  // eslint-disable-next-line react-hooks/incompatible-library -- see IssuePolicyPage
  const productId = watch('productId');
  const beneficiaryRows = watch('beneficiaries');
  const applicantPartyId = watch('applicantPartyId');
  const agentOfRecordId = watch('agentOfRecordId');

  // Who will actually earn on the policy this case issues. The server binds the introducing
  // agent at issuance, so this reads the same fact rather than keeping a second copy of it.
  const loadParty = usePartyStore((s) => s.loadParty);
  const applicant = usePartyStore(selectParty(applicantPartyId));
  useEffect(() => {
    if (applicantPartyId) void loadParty(applicantPartyId);
  }, [applicantPartyId, loadParty]);
  const introducingAgentPartyId = applicant.data?.registeredByPartyId ?? null;

  // Derived from the live rows, not stored: this console's lint bans synchronous setState in
  // an effect, and a second copy of the total could only ever disagree with the rows.
  const beneficiaryTotal = beneficiaryRows.reduce((sum, r) => {
    const value = Number(r.sharePercent);
    return sum + (Number.isFinite(value) ? value : 0);
  }, 0);
  const beneficiaryTotalOk =
    Math.abs(beneficiaryTotal - 100) <= 0.005 || beneficiaryRows.length === 0;
  const snapshot = useProductStore(selectProductSnapshot(productId));

  useEffect(() => {
    if (!productId) return;
    void loadSnapshot(productId);
  }, [productId, loadSnapshot]);

  const selectedProduct = (products.data ?? []).find((p) => p.productId === productId);

  useEffect(() => {
    if (snapshot.data?.productVersionId) {
      setValue('productVersionId', snapshot.data.productVersionId);
    }
    if (selectedProduct?.defaultCurrency) {
      setValue('sumAssuredCurrency', selectedProduct.defaultCurrency);
    }
  }, [snapshot.data, selectedProduct, setValue]);

  // An annuity purchase (product step 5): the version's forms, and the choice the applicant makes.
  // A deferred annuity (D2) is told apart by its vesting terms: it records a retirement age instead.
  const isAnnuityProduct = selectedProduct?.category === 'ANNUITY';
  const productVersionId = watch('productVersionId');
  const annuityTerms = useAnnuityTerms(isAnnuityProduct ? productId : '', isAnnuityProduct ? productVersionId : '');
  const vestingTerms = annuityTerms?.terms?.vesting ?? null;
  const isDeferredAnnuity = isAnnuityProduct && vestingTerms != null;
  const isAnnuity = isAnnuityProduct && !isDeferredAnnuity;
  const annuityFormCode = watch('annuityFormCode');
  const annuityFormIsJoint =
    annuityTerms?.terms?.forms.find((f) => f.formCode === annuityFormCode)?.joint ?? false;
  useEffect(() => {
    setValue('isAnnuity', isAnnuity);
    setValue('isDeferredAnnuity', isDeferredAnnuity);
    setValue('annuityJointRequired', isAnnuity && annuityFormIsJoint);
  }, [isAnnuity, isDeferredAnnuity, annuityFormIsJoint, setValue]);

  // The vesting date the retirement age gives: the life assured's date of birth plus that age.
  const lifeAssuredPartyId = watch('lifeAssuredPartyId');
  const lifeAssured = usePartyStore(selectParty(lifeAssuredPartyId));
  useEffect(() => {
    if (lifeAssuredPartyId) void loadParty(lifeAssuredPartyId);
  }, [lifeAssuredPartyId, loadParty]);
  const annuitantBorn = (lifeAssuredPartyId ? lifeAssured.data : applicant.data)?.dateOfBirth ?? null;

  // A funeral plan (family funeral cover): the life assured -- else the applicant -- is the main member.
  const isFuneral = selectedProduct?.category === 'FUNERAL';
  // A fixed-term deposit is paid once -- the portfolio UnderwritingApiImpl.refuseAnUnissuableDeposit refuses any
  // other frequency on (2026-10-21). It used to be refused only when the case was opened, after everything else on
  // this form had already been filled in; filtering the choice here means MONTHLY can never be picked at all.
  const isDeposit = selectedProduct?.portfolioCode === 'DEP';

  /**
   * A single premium is refused over twelve months of cover, so it is not offered there either.
   *
   * <p>The rule is the SERVER's -- rate_per_mille is an annual rate, so one charge can only span a year until a
   * single-premium basis exists -- and quotePremium enforces it whatever this form shows. Mirrored here only as an
   * affordance: a staff member should not be able to pick an option that is certain to be refused, which is how
   * this was found. The term, not the product, decides it.
   */
  const requestedTermMonths = watch('requestedTermMonths');
  const singleRefusedByTerm = Number(requestedTermMonths) > 12;

  /**
   * A product that sells exactly ONE term fills that term in itself.
   *
   * <p>The bounds are the version's own ({@code EligibilityBounds}) and openCase refuses a term outside them --
   * "A term of 6 months is below this product's minimum of 60" is how this was found, on an education plan sold
   * on a single five-year term. The server rule is right and stays; what was wrong is that the form invited a
   * number it was certain to reject. Where the minimum and the maximum are the same figure there is nothing to
   * choose, so the field is written and locked rather than typed and refused.
   *
   * <p>Where the term is merely BOUNDED -- a range with room in it -- nothing is written: the choice is real.
   * The bounds are stated as a hint instead, which is true before anything is typed, rather than as an error
   * nobody sees until they have already broken the rule.
   */
  const termBounds = snapshot.data?.eligibility ?? null;
  const fixedTermMonths =
    termBounds?.minTermMonths != null && termBounds.minTermMonths === termBounds.maxTermMonths
      ? termBounds.minTermMonths
      : null;
  useEffect(() => {
    if (fixedTermMonths == null) return;
    if (getValues('requestedTermMonths') !== String(fixedTermMonths)) {
      setValue('requestedTermMonths', String(fixedTermMonths));
    }
  }, [fixedTermMonths, setValue, getValues]);
  const termHint =
    fixedTermMonths != null
      ? `Sold on one term only: ${formatMonths(fixedTermMonths)}. Filled in here and not editable.`
      : termBounds?.minTermMonths != null && termBounds.maxTermMonths != null
        ? `This product sells terms from ${formatMonths(termBounds.minTermMonths)} to ${formatMonths(termBounds.maxTermMonths)}.`
        : termBounds?.minTermMonths != null
          ? `This product's shortest term is ${formatMonths(termBounds.minTermMonths)}.`
          : termBounds?.maxTermMonths != null
            ? `This product's longest term is ${formatMonths(termBounds.maxTermMonths)}.`
            : undefined;
  const [funeralTerms, setFuneralTerms] = useState<FuneralTermsView | null>(null);
  useEffect(() => {
    if (!isFuneral || !productId || !productVersionId) return undefined;
    let live = true;
    getFuneralTerms(productId, productVersionId).then((t) => { if (live) setFuneralTerms(t); }, () => undefined);
    return () => { live = false; };
  }, [isFuneral, productId, productVersionId]);
  useEffect(() => {
    setValue('isFuneral', isFuneral);
    // A funeral plan is paid monthly, quarterly or annually (FuneralQuoter): a single premium chosen for another
    // product is cleared rather than left selected behind an option the list no longer shows.
    if (isFuneral && getValues('premiumFrequency') === 'SINGLE') setValue('premiumFrequency', '');
  }, [isFuneral, setValue, getValues]);
  useEffect(() => {
    if (isDeposit && getValues('premiumFrequency') !== 'SINGLE') setValue('premiumFrequency', 'SINGLE');
  }, [isDeposit, setValue, getValues]);

  // A unit-linked case (product step 6): the version's funds, premium minimums and sum-assured multiples.
  // One split row per offered fund, set when the terms arrive.
  const isUnitLinked = selectedProduct?.category === 'UNIT_LINKED';
  const [unitLinkedTerms, setUnitLinkedTerms] = useState<UnitLinkedTermsView | null>(null);
  useEffect(() => {
    if (!isUnitLinked || !productId || !productVersionId) return undefined;
    let live = true;
    getUnitLinkedTerms(productId, productVersionId).then((t) => {
      if (!live) return;
      setUnitLinkedTerms(t);
      setValue('ulSplit', (t?.fundCodes ?? []).map((fundCode) => ({ fundCode, percent: '' })));
    }, () => undefined);
    return () => { live = false; };
  }, [isUnitLinked, productId, productVersionId, setValue]);
  useEffect(() => {
    setValue('isUnitLinked', isUnitLinked);
  }, [isUnitLinked, setValue]);

  // An education-formula plan (2026-12-17): the customer's options, priced live; the case opens at the target they
  // price -- in budget mode the one the budget buys -- written into the sum assured from the quote, never typed.
  const educationTerms = useEducationTerms(productId, productVersionId, selectedProduct?.portfolioCode);
  const isEducation = educationTerms !== null;
  useEffect(() => {
    setValue('isEducation', isEducation);
    if (isEducation && getValues('premiumPayingTermMonths') !== '') setValue('premiumPayingTermMonths', '');
  }, [isEducation, setValue, getValues]);
  const educationChoice = useEducationChoice(control, isEducation);
  const fillEducationTarget = useCallback((quote: EducationQuoteView | null) => {
    const amount = quote ? quote.originalSumAssured.toFixed(2) : '';
    if (getValues('isEducation') && getValues('sumAssuredAmount') !== amount) {
      setValue('sumAssuredAmount', amount, { shouldValidate: amount !== '', shouldDirty: true });
    }
  }, [getValues, setValue]);

  // A term account (2026-10-21): a savings product whose version carries a rate band. The case names the rate inside
  // it. Asked only of a savings (SAV) product -- every term account is one.
  const termAccountTerms = useTermAccountTerms(productId, productVersionId, selectedProduct?.portfolioCode);
  const isTermAccount = termAccountTerms !== null;
  // An ordinary savings account (2026-10-29): its policy bills exactly this amount -- once, or at the frequency below.
  const isSavingsAccount = selectedProduct?.portfolioCode === 'SAV' && !isTermAccount;
  useEffect(() => {
    setValue('isTermAccount', isTermAccount);
    setValue('termAccountMinRate', termAccountTerms?.minRatePercent != null ? String(termAccountTerms.minRatePercent) : '');
    setValue('termAccountMaxRate', termAccountTerms?.maxRatePercent != null ? String(termAccountTerms.maxRatePercent) : '');
  }, [isTermAccount, termAccountTerms, setValue]);
  // A term account is worked either way round (the user, 2026-10-22): type what is wanted at maturity and the
  // contribution is worked out, or type the contribution and what it pays at maturity is. Whichever was typed last
  // leads; the other is filled from the quotation. The amount at maturity is not part of the case.
  const [termAccountTarget, setTermAccountTarget] = useState('');
  const [leads, setLeads] = useState<'target' | 'contribution'>('target');
  const [targetError, setTargetError] = useState<string | null>(null);
  // The answers, written in as they arrive. Stable, so the quotation's effects run once per answer.
  const fillSolvedContribution = useCallback((amount: string) => {
    if (getValues('sumAssuredAmount') !== amount) {
      setValue('sumAssuredAmount', amount, { shouldValidate: true, shouldDirty: true });
    }
  }, [getValues, setValue]);
  const fillProjectedMaturity = useCallback((amount: string) => setTermAccountTarget(amount), []);
  const targetSet = isTermAccount && termAccountTarget.trim() !== '';
  const contributionSet = isTermAccount && (watch('sumAssuredAmount') ?? '').trim() !== '';
  const mainMemberParty = (lifeAssuredPartyId ? lifeAssured.data : applicant.data) ?? null;
  const mainMember = mainMemberParty
    ? { name: mainMemberParty.displayName ?? 'Main member', dateOfBirth: mainMemberParty.dateOfBirth ?? null }
    : null;
  const retirementAge = watch('retirementAge');
  const vestsOn = annuitantBorn && /^\d+$/.test(retirementAge) ? addYears(annuitantBorn, Number(retirementAge)) : null;

  // A savings product that keeps an account (SAV, PEN, DANN): the account charges its policy will carry (2026-10-09).
  const keepsAccount = ['SAV', 'PEN', 'DANN'].includes(selectedProduct?.portfolioCode ?? '');
  const [chargeIds, setChargeIds] = useState<string[]>([]);
  // Where the quotation panel's answer stands (2026-11-15). A refused quotation -- a term the product does not offer,
  // say -- used to leave "Open case" live, so a case could be opened on terms the panel had just said no to.
  const [quoteState, setQuoteState] = useState<QuoteState>('incomplete');
  const quoteRefused = quoteState === 'refused';

  async function onSubmit(values: OpenCaseFormValues) {
    await openCase({ ...toApiRequest(values), ...(keepsAccount && chargeIds.length > 0 ? { accountChargeIds: chargeIds } : {}) });
    const result = useUnderwritingStore.getState().opening;
    if (result.status === 'success' && result.data?.caseId) {
      navigate(`../${result.data.caseId}`, { relative: 'path' });
    }
  }

  return (
    <>
      <PageHeader
        breadcrumb={[{ label: 'Underwriting', to: '/staff/underwriting' }]}
        title="Open an underwriting case"
      />

      <FormLayout formId="open-case-form" outlineLabel="Underwriting case sections">
      <form
        className="space-y-4"
        onSubmit={(e) => {
          if (isTermAccount && !targetSet && !contributionSet) {
            e.preventDefault();
            setTargetError('Enter what the customer wants at maturity, or the contribution');
            return;
          }
          void handleSubmit(onSubmit)(e);
        }}
      >
        <RequiredNote />
        <UnsavedGuard when={isDirty && !isSubmitting} what="This underwriting case" />
        <div data-outline="Applicant and product" className="space-y-4">
        {/* "Applicant" is who proposes; "life assured" is whose mortality is assessed.
            Labelled by what they mean rather than by the column name, which is the
            broader problem this console still has elsewhere. */}
        <FormField required label="Applicant" error={errors.applicantPartyId?.message}>
          <Controller
            control={control}
            name="applicantPartyId"
            render={({ field }) => (
              <PartyPicker
                value={field.value || null}
                onChange={(partyId) => field.onChange(partyId ?? '')}
                placeholder="Search for the applicant by name"
              />
            )}
          />
        </FormField>

        <FormField
          label="Life assured (leave blank if the applicant insures themselves)"
          error={errors.lifeAssuredPartyId?.message}
        >
          <Controller
            control={control}
            name="lifeAssuredPartyId"
            render={({ field }) => (
              <PartyPicker
                value={field.value || null}
                onChange={(partyId) => field.onChange(partyId ?? '')}
                placeholder="Search for the life assured by name"
              />
            )}
          />
        </FormField>

        <FormField required label="Product" error={errors.productId?.message}>
          {isInitialLoad(products) ? (
            <p className="text-xs text-muted-foreground">Loading products…</p>
          ) : products.status === 'error' ? (
            <p className="text-xs text-status-danger-fg">Could not load products.</p>
          ) : (
            // Single-life products only. A group or credit-life product proposed here was issued as one
            // policy covering nobody; the server now refuses it, and those are set up from Group schemes /
            // Credit-life schemes instead.
            <Controller
              control={control}
              name="productId"
              render={({ field }) => (
                <ProductChooser
                  products={products.data ?? []}
                  allow={isSingleLifeProduct}
                  value={field.value}
                  onChange={(id) => field.onChange(id)}
                />
              )}
            />
          )}
          {productId && isInitialLoad(snapshot) && (
            <p className="mt-1 text-xs text-muted-foreground">Resolving product version…</p>
          )}
          {/* A product with no version in force today -- its only version retired, or not yet
              effective -- cannot be proposed. Said here, in the server's words: the version id is
              a hidden field, so without this "Open case" refused silently, with nothing on screen
              saying why. */}
          {productId && snapshot.status === 'error' && snapshot.error && (
            <div className="mt-1">
              <InlineError sticky error={snapshot.error} />
            </div>
          )}
          {productId && snapshot.status !== 'error' && errors.productVersionId?.message && (
            <p role="alert" className="mt-1 text-xs text-status-danger-fg">
              This product&apos;s version has not resolved yet. Wait a moment, or choose the product again.
            </p>
          )}
        </FormField>

        {/* A term account: what is wanted at maturity, or the contribution -- either one, and the other follows. */}
        {isTermAccount && (
          <FormField
            label="Wanted at maturity"
            error={targetError ?? undefined}
            hint={leads === 'contribution' && targetSet
              ? 'Worked out from the contribution: what it pays at maturity.'
              : 'Or type the contribution below, and this fills itself.'}
          >
            <MoneyInput
              placeholder="5000000"
              value={termAccountTarget}
              onValueChange={(typed) => {
                setTermAccountTarget(typed);
                setLeads('target');
                setTargetError(null);
                // Typed away to nothing, the contribution it worked out goes with it.
                if (typed.trim() === '') setValue('sumAssuredAmount', '');
              }}
            />
          </FormField>
        )}

        {/* A box nobody can type in is not shown (the user, 2026-12-18). An education plan's target comes from its
            options below, and a funeral plan's from the plan chosen (shown beside it); both still fill the form. */}
        {!isEducation && !isFuneral && (
        <div className="grid grid-cols-[1fr_auto] gap-2">
          <FormField required
            label={isDeferredAnnuity || isTermAccount ? 'Contribution per payment'
              : isSavingsAccount ? 'Opening deposit, or contribution per payment' : isAnnuity ? 'Purchase price'
              : 'Sum assured'}
            // A worked-out contribution has nothing to correct by hand: what is missing is what it is worked out from.
            error={isTermAccount && leads === 'target'
              ? (errors.sumAssuredAmount && targetSet ? 'Not worked out yet: choose the rate, term and how often it is paid' : undefined)
              : errors.sumAssuredAmount?.message}
            hint={isTermAccount && leads === 'target' && contributionSet
              ? 'Worked out from the amount wanted at maturity.'
              : isSavingsAccount ? 'Billed exactly as typed: once if paid once, or each time at the frequency chosen. At least the account’s minimum balance.'
                : undefined}
          >
            <MoneyInput
              placeholder="1500000.00"
              {...register('sumAssuredAmount', {
                onChange: (e: { target: { value: string } }) => {
                  if (!isTermAccount) return;
                  setLeads('contribution');
                  setTargetError(null);
                  // Typed away to nothing, what it worked out at maturity goes with it.
                  if (e.target.value.trim() === '') setTermAccountTarget('');
                },
              })}
            />
          </FormField>
          <FormField required label="Currency" error={errors.sumAssuredCurrency?.message}>
            <Input
              className="w-20 uppercase"
              {...register('sumAssuredCurrency')}
            />
          </FormField>
        </div>
        )}

        {/*
          THE INTRODUCING AGENT WINS, so this field is replaced rather than silently overridden.

          The agent who registered a client is bound as the agent of record when the policy is
          issued — a business rule, not a default — so anything typed here is ignored for a
          client who has one. A field that accepts a value and then discards it is worse than no
          field at all: whoever opened the case believes they attributed the sale, and did not.

          Named rather than merely suppressed. A decision that accepts this case issues a real
          policy and pays a real person; who that is belongs on screen before the case is opened.
        */}
        {introducingAgentPartyId ? (
          <FormField label="Agent of record">
            <div className="rounded-md border border-border bg-surface-muted px-3 py-2 text-xs">
              <PartyName partyId={introducingAgentPartyId} />
            </div>
            <p className="mt-1 text-xs text-subtle-foreground">
              The client&rsquo;s agent. Not editable here.
            </p>
          </FormField>
        ) : (
          <FormField label="Agent of record" error={errors.agentOfRecordId?.message}>
            {/*
              A picker, not a uuid box — see IssuePolicyPage's note. The case carries this value
              all the way to issuance, so a uuid mistyped here surfaced as a policy attributed to
              nobody, one step removed from the form that caused it.
            */}
            <AgentPicker
              value={agentOfRecordId || null}
              onChange={(agentId) =>
                setValue('agentOfRecordId', agentId ?? '', { shouldValidate: true })
              }
            />
            <p className="mt-1 text-xs text-subtle-foreground">
              Blank = direct sale, no commission
            </p>
          </FormField>
        )}
        </div>

        {/* Where the business came from. Last and grouped: all three are optional, and the
            risk — who, what product, how much — is what the form is actually for. */}
        <fieldset data-outline="Source" className="border-t border-border pt-3">
          <legend className="pr-2 text-eyebrow text-heading uppercase">
            Source
          </legend>

          <div className="grid grid-cols-2 gap-3">
            <FormField label="Branch" hint="Blank takes the agent's branch, or yours.">
              <Controller
                control={control}
                name="branchCode"
                render={({ field }) => (
                  <BranchSelect value={field.value} onChange={field.onChange} allowNone noneLabel="Default" />
                )}
              />
            </FormField>

            <FormField label="Sales channel" hint="Follows the agent who sold it. With no agent, Direct or Digital.">
              <Select {...register('salesChannel')}>
                <option value="">Default</option>
                {Object.keys(CHANNEL_LABEL).map((c) => (
                  <option key={c} value={c}>
                    {CHANNEL_LABEL[c]}
                  </option>
                ))}
              </Select>
            </FormField>

            <FormField label="Source of business" error={errors.sourceOfBusiness?.message}>
              <Input
                placeholder="e.g. Bancassurance"
                {...register('sourceOfBusiness')}
              />
            </FormField>

            <div className="col-span-2">
              <FormField
                label="Proposed commencement date"
                error={errors.proposedCommencementDate?.message}
              >
                <Controller
                  control={control}
                  name="proposedCommencementDate"
                  render={({ field }) => (
                    <DatePicker
                      value={field.value || null}
                      onChange={(iso) => field.onChange(iso ?? '')}
                    />
                  )}
                />
              </FormField>
            </div>
          </div>
        </fieldset>

        {/*
          What the applicant asks for about the CONTRACT, as distinct from the risk above.

          These only ever existed on the manual issue form, which made it the only screen able
          to produce a complete policy: one issued on the normal path had no term, no maturity
          date -- it is derived from commencement plus term -- and nobody nominated, because
          nobody had ever asked. That is very likely why staff reached for manual issue.

          All optional. A product that does not term genuinely has none, and a proposal taken
          with the nomination blank is routine rather than incomplete.
        */}
        <fieldset data-outline="What they are asking for" className="space-y-4 border-t border-border pt-3">
          <legend className="pr-2 text-eyebrow text-heading uppercase">What the applicant is asking for</legend>

          {isAnnuity && annuityTerms?.error != null && (
            <InlineError sticky error={annuityTerms.error as Parameters<typeof InlineError>[0]['error']} />
          )}
          {isAnnuity && annuityTerms?.terms && (
            <AnnuityPurchaseFields
              terms={annuityTerms.terms}
              productVersionId={productVersionId}
              formCode={annuityFormCode}
              frequency={watch('annuityFrequency')}
              jointLifePartyId={watch('annuityJointLifePartyId')}
              annuitantPartyId={watch('lifeAssuredPartyId') || applicantPartyId}
              purchasePrice={watch('sumAssuredAmount')}
              register={register}
              control={control}
              errors={errors}
            />
          )}

          {/* A deferred annuity (D2): saves to the retirement age; its form is chosen when it vests. */}
          {isDeferredAnnuity && vestingTerms && (
            <div className="grid grid-cols-2 gap-4">
              <FormField required label="Retirement age" error={errors.retirementAge?.message}>
                <Input inputMode="numeric" placeholder={String(vestingTerms.minVestingAge)} {...register('retirementAge')} />
                <p className="mt-1 text-xs text-subtle-foreground">
                  Between {vestingTerms.minVestingAge} and {vestingTerms.maxVestingAge}.{' '}
                  {vestsOn
                    ? `Vests on ${formatDate(vestsOn)}`
                    : annuitantBorn
                      ? ''
                      : "Record the applicant's date of birth to see the vesting date"}
                </p>
              </FormField>
            </div>
          )}

          {/* A funeral plan: the plan, the family, and the server's quote of it as it is typed. */}
          {isFuneral && funeralTerms && (
            <FuneralLivesFields terms={funeralTerms}
              mainMember={mainMember} register={register} control={control} errors={errors} setValue={setValue} />
          )}

          {keepsAccount && (
            <div className="rounded-md border border-border p-3">
              <AccountChargePicker value={chargeIds} onChange={setChargeIds} legend="Account charges for this policy"
                productId={productId || undefined} versionId={productVersionId || undefined} />
            </div>
          )}

          {/* A unit-linked case: the premium, the fund split, and the version's bounds as they are typed. */}
          {isUnitLinked && unitLinkedTerms && (
            <UnitLinkedChoiceFields terms={unitLinkedTerms} register={register} control={control} errors={errors}
              currency={watch('sumAssuredCurrency') || 'TZS'} />
          )}

          {/* An education plan: what the customer wants, the extra cover, inflation and how the money is paid. */}
          {isEducation && educationTerms && (
            <EducationChoiceFields terms={educationTerms} register={register} control={control} errors={errors}
              currency={watch('sumAssuredCurrency') || 'TZS'} />
          )}

          {/* An annuity has no term and no premium frequency: one single premium, paid for life. */}
          {!isAnnuity && (
          <div className="grid grid-cols-2 gap-4">
            {/* A funeral plan renews yearly: no term. */}
            {!isDeferredAnnuity && !isFuneral && (
              <>
                <FormField
                  required={isTermAccount || isEducation}
                  label={isUnitLinked ? 'Term (months; blank for whole of life)' : 'Term (months)'}
                  error={errors.requestedTermMonths?.message}
                  hint={isEducation ? 'Whole years: 60, 72 … 240. Paid for the whole term.' : termHint}
                >
                  <Input
                    placeholder="120"
                    readOnly={fixedTermMonths != null}
                    {...register('requestedTermMonths')}
                  />
                </FormField>

                {/* A unit-linked policy pays its premiums for as long as it runs; an education plan for its whole term. */}
                {!isUnitLinked && !isEducation && (
                  <FormField
                    label="Premium-paying term (months)"
                    error={errors.premiumPayingTermMonths?.message}
                  >
                    <Input
                      placeholder={watch('premiumFrequency') === 'SINGLE' ? 'Blank — paid once' : 'Same as the term'}
                      {...register('premiumPayingTermMonths')}
                    />
                  </FormField>
                )}
              </>
            )}

            <FormField
              required={isFuneral || isUnitLinked || isDeferredAnnuity || isEducation}
              label={isDeferredAnnuity ? 'Contribution frequency' : 'Premium frequency'}
              error={errors.premiumFrequency?.message}
              hint={isDeposit ? 'Paid once — a fixed-term deposit takes no recurring premium.' : undefined}
            >
              <Select {...register('premiumFrequency')} disabled={isDeposit}>
                {/* Blank first and selected by default: a frequency the applicant did not
                    state is not monthly, and it is what the issued policy is billed on. */}
                <option value="">Not stated</option>
                {PREMIUM_FREQUENCIES.filter(
                  (f) =>
                    !((isFuneral || isEducation) && f === 'SINGLE') &&
                    !(f === 'SINGLE' && singleRefusedByTerm) &&
                    !(isDeposit && f !== 'SINGLE'),
                ).map((f) => (
                  <option key={f} value={f}>
                    {PREMIUM_FREQUENCY_LABELS[f]}
                  </option>
                ))}
              </Select>
            </FormField>

            {isTermAccount && termAccountTerms && (
              <FormField required
                label="Rate (% a year)"
                error={errors.proposedRatePercent?.message}
                hint={`This product offers ${termAccountTerms.minRatePercent}% to ${termAccountTerms.maxRatePercent}%. No withdrawals before the term ends.`}
              >
                <Input inputMode="decimal" placeholder={String(termAccountTerms.minRatePercent)} {...register('proposedRatePercent')} />
              </FormField>
            )}
          </div>
          )}

          {/*
            The same rows the issue form uses, from the same component and the same schema.
            Not a second nomination editor: the two lists have to mean exactly the same thing
            for the issuance listener to MAP one to the other rather than interpret it.
          */}
          <div className="rounded-md border border-border p-3">
            <p className="mb-2 text-xs font-medium text-muted-foreground">
              Beneficiary nominations (optional)
            </p>
            <div className="space-y-3">
              {beneficiaryFields.map((field, index) => {
                const type = beneficiaryRows[index]?.type ?? 'PARTY';
                const rowError = errors.beneficiaries?.[index];
                return (
                  <BeneficiaryRow
                    key={field.id}
                    type={type}
                    typeField={register(`beneficiaries.${index}.type`)}
                    designeeField={register(`beneficiaries.${index}.freeformDesignee`)}
                    shareField={register(`beneficiaries.${index}.sharePercent`)}
                    revocableField={register(`beneficiaries.${index}.revocable`)}
                    party={
                      <Controller
                        control={control}
                        name={`beneficiaries.${index}.partyId`}
                        render={({ field: partyField }) => (
                          <PartyPicker
                            value={partyField.value || null}
                            onChange={(partyId) => partyField.onChange(partyId ?? '')}
                            placeholder="Search for the beneficiary by name"
                          />
                        )}
                      />
                    }
                    onRemove={() => removeBeneficiary(index)}
                    error={
                      rowError?.partyId?.message ??
                      rowError?.freeformDesignee?.message ??
                      rowError?.sharePercent?.message
                    }
                  />
                );
              })}
            </div>
            <Button
              type="button"
              size="sm"
              variant="ghost"
              className="-ml-2 mt-2"
              onClick={() => appendBeneficiary(blankBeneficiaryRow())}
            >
              <Plus />
              Add beneficiary
            </Button>
            <p
              className={`mt-2 text-xs ${
                beneficiaryTotalOk ? 'text-muted-foreground' : 'text-status-danger-fg'
              }`}
            >
              Total: {beneficiaryTotal}%{' '}
              {!beneficiaryTotalOk && '— must sum to 100% (or be empty)'}
            </p>
          </div>
        </fieldset>

        {/* Under the form and before the case exists, so the price is seen while the application is still being
            written rather than after it has been filed (2026-10-16). It creates nothing. */}
        <QuotationPreview
          inputs={{
            productId,
            sumAssuredAmount: watch('sumAssuredAmount'),
            sumAssuredCurrency: watch('sumAssuredCurrency'),
            frequency: watch('premiumFrequency'),
            policyTermMonths: watch('requestedTermMonths'),
            dateOfBirth: applicant.data?.dateOfBirth,
            sex: applicant.data?.sex,
            smokerStatus: applicant.data?.smokerStatus,
            occupationClass: applicant.data?.occupationClass,
          }}
          premiumPayingTermMonths={watch('premiumPayingTermMonths')}
          commencementDate={watch('proposedCommencementDate')}
          // How this product is priced, which decides what the panel can even ask for: a premium off a rate table,
          // a deposit's maturity, an account's rate, or a figure its own fields above already work out.
          portfolioCode={selectedProduct?.portfolioCode}
          productVersionId={productVersionId}
          applicantPartyId={applicantPartyId}
          onQuoteState={setQuoteState}
          // An education plan: priced by its formula on the options above, for the life assured (else the applicant),
          // on the commission basis the case will carry -- a named agent of record, or the agent who registered the client.
          education={isEducation
            ? {
                productId,
                productVersionId,
                choice: educationChoice,
                termMonths: watch('requestedTermMonths'),
                frequency: watch('premiumFrequency'),
                dateOfBirth: mainMemberParty?.dateOfBirth ?? null,
                commencement: watch('proposedCommencementDate'),
                channel: educationChannel(Boolean(agentOfRecordId), Boolean(introducingAgentPartyId)),
              }
            : undefined}
          onEducationQuote={fillEducationTarget}
          // A funeral plan is priced from the plan and the family, not from a sum assured: the panel asks for its
          // price with the same rows the family fields above collect.
          funeral={
            isFuneral
              ? {
                  planCode: watch('funeralPlanCode'),
                  mainMember,
                  dependants: (watch('funeralDependants') ?? []).map((d) => ({
                    role: d.role,
                    fullName: d.fullName,
                    dateOfBirth: d.dateOfBirth,
                    student: d.student,
                  })),
                }
              : undefined
          }
          termAccount={
            isTermAccount
              ? {
                  ratePercent: watch('proposedRatePercent'),
                  // Sent only while it leads: otherwise the contribution is quoted and this is its answer.
                  targetAmount: leads === 'target' ? termAccountTarget : '',
                  onUseContribution: fillSolvedContribution,
                  onUseMaturity: leads === 'contribution' ? fillProjectedMaturity : undefined,
                }
              : undefined
          }
        />

        {opening.status === 'error' && opening.error && (
          <InlineError error={opening.error} />
        )}

        {quoteRefused && (
          <p role="status" className="text-sm text-status-danger-fg">
            This case cannot be opened: the quotation above was refused. Change what it names and try again.
          </p>
        )}

        <div className="flex items-center gap-2">
          <Button
            type="submit"
            variant="primary"
            pending={opening.status === 'loading'}
            disabled={quoteRefused}
          >
            Open case
          </Button>
          <Button asChild variant="ghost">
            <Link to=".." relative="path">
              Cancel
            </Link>
          </Button>
        </div>
      </form>
      </FormLayout>
    </>
  );
}
