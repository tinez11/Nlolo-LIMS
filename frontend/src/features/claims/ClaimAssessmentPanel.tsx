import { zodResolver } from '@hookform/resolvers/zod';
import { useEffect } from 'react';
import { useForm } from 'react-hook-form';
import { Button } from '@/components/ui/button';
import { FormField } from '@/components/FormField';
import { formatMoney } from '@/lib/money';
import {
  selectClaimableCover,
  selectSubmittingAssessment,
  useClaimStore,
} from '@/store/claimStore';
import {
  blankSubmitClaimAssessmentForm,
  submitClaimAssessmentSchema,
  toApiRequest,
  type SubmitClaimAssessmentFormValues,
} from './submitClaimAssessmentForm';
import { Input, Textarea } from '@/components/ui/input';
import { InlineError } from '@/components/InlineError';
import { Receipt } from '@/components/Receipt';
import { LenderBalance } from './LenderBalance';
import { CheckboxField } from '@/components/ui/checkbox';
import { VALIDATE_ON_TOUCH } from '@/lib/formTiming';
import { MoneyInput } from '@/components/ui/money-input';

/**
 * `POST /claims/{claimId}/assessments` -- `CLAIMS_ASSESSOR` role only, rendered
 * by the parent only for a claim currently REGISTERED, REOPENED, or
 * UNDER_ASSESSMENT. Unlike underwriting's single-shot assessment, a claim may
 * carry several before a decision is made (`Claim.beginAssessment()` is a no-op
 * once already UNDER_ASSESSMENT, not a 409), so this form stays usable and
 * resets itself after each successful submission rather than disappearing.
 *
 * The "last submission" note below is session-memory only. `GET
 * /claims/{claimId}/assessments` now exists, but it answers a different
 * question -- what has been recorded on this claim by anyone -- and is read by
 * the settlement panel, where the decision is made. What this note reports is
 * narrower and still worth keeping: what YOU just sent, so a double-submit is
 * visible.
 */
export function ClaimAssessmentPanel({ claimId }: { claimId: string }) {
  const submitAssessment = useClaimStore((s) => s.submitAssessment);
  const resetSubmitAssessment = useClaimStore((s) => s.resetSubmitAssessment);
  const submitting = useClaimStore(selectSubmittingAssessment(claimId));
  const loadClaimableCover = useClaimStore((s) => s.loadClaimableCover);
  const coverResource = useClaimStore(selectClaimableCover(claimId));

  // Same reset-on-mount discipline as every other keyed mutation resource on
  // this console: `submittingAssessment` outlives this panel's own
  // mount/unmount, so a previous visit's rejection would otherwise resurface
  // immediately on a fresh navigation to the same claim.
  useEffect(() => {
    resetSubmitAssessment(claimId);
    void loadClaimableCover(claimId);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [claimId]);

  const cover = coverResource.data?.claimableCover ?? null;

  const {
    register,
    handleSubmit,
    reset,
    formState: { errors },
  } = useForm<SubmitClaimAssessmentFormValues>({
    ...VALIDATE_ON_TOUCH,
    resolver: zodResolver(submitClaimAssessmentSchema(cover)),
    defaultValues: blankSubmitClaimAssessmentForm(),
  });

  /*
    The recommendation starts at the full cover, which is the correct opening
    position for the commonest case by far: a death claim on credit life pays
    the outstanding balance exactly. An assessor who finds a reason to recommend
    less types it; one who does not is not made to transcribe a figure the
    platform already knows.

    A slow read never overwrites what was typed. `keepDirtyValues` makes that true by construction: the reset fills
    only fields nobody has touched. It used to be guarded on `isDirty` from the last render, which a read landing
    between a keystroke and the next render got past -- the e2e run of 2026-10-22 once saw findings typed straight
    after the page opened wiped to "Findings are required" by the cover arriving.
  */
  useEffect(() => {
    if (!cover) return;
    reset(blankSubmitClaimAssessmentForm(cover), { keepDirtyValues: true });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [cover?.amount, cover?.currencyCode]);

  async function onSubmit(values: SubmitClaimAssessmentFormValues) {
    await submitAssessment(claimId, toApiRequest(values));
    if (useClaimStore.getState().submittingAssessment[claimId]?.status === 'success') {
      reset(blankSubmitClaimAssessmentForm(cover));
    }
  }

  const last = submitting.status === 'success' ? submitting.data : null;

  /*
    SAID, once it is recorded (2026-11-02). The form used to reset in place with one muted line at its foot, and the
    history that proved the assessment landed sat below a tall form -- so an assessor pressed Submit and saw a screen
    that looked exactly as it had before. The receipt says what was recorded and what happens next; another
    assessment is one click away, because a claim may carry several.
  */
  if (last) {
    return (
      <div className="p-4">
        <Receipt
          heading="Assessment recorded"
          lines={[
            { label: 'Recommended', value: formatMoney(last.recommendedAmount) },
            ...(last.fraudIndicator ? [{ label: 'Fraud review', value: 'Flagged' }] : []),
          ]}
          note="Next, a claims manager decides the payout. It is listed under Assessments below."
          onward={
            <Button type="button" size="sm" variant="outline" onClick={() => resetSubmitAssessment(claimId)}>
              Add another assessment
            </Button>
          }
        />
      </div>
    );
  }

  return (
    <>
      <form className="space-y-3 p-4" onSubmit={(e) => void handleSubmit(onSubmit)(e)}>
        <FormField required label="Findings" error={errors.findings?.message}>
          <Textarea
            className="min-h-20"
            placeholder="Standard risk, no adverse findings"
            {...register('findings')}
          />
        </FormField>

        <div className="grid grid-cols-[1fr_auto] gap-2">
          <FormField required
            label="Recommended amount"
            error={errors.recommendedAmount?.message}
            // Was a blank field with a placeholder of 1500000.00 -- a number
            // nobody chose, on a form whose entire output is a number.
            hint={
              cover
                ? `Covered for ${formatMoney(cover)} — the most this claim can pay`
                : coverResource.status === 'error'
                  ? 'Could not read what this claim is covered for'
                  : undefined
            }
          >
            <MoneyInput {...register('recommendedAmount')} />
          </FormField>
          <FormField required label="Currency" error={errors.recommendedCurrency?.message}>
            <Input
              className="w-20 uppercase"
              {...register('recommendedCurrency')}
            />
          </FormField>
        </div>

        <LenderBalance cover={coverResource.data} />

        <CheckboxField label="Flag for fraud review" {...register('fraudIndicator')} />

        {submitting.status === 'error' && submitting.error && (
          <InlineError error={submitting.error} />
        )}

        <div>
          <Button type="submit" size="sm" variant="primary" pending={submitting.status === 'loading'}>
            Submit assessment
          </Button>
        </div>
      </form>
    </>
  );
}
