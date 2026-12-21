import { z } from 'zod';
import { payoutRouteFields, refineRoute } from '@/features/payments/payoutRoute';

/**
 * The money-moving forms on a savings account (product step 3).
 *
 * Every amount stays a STRING to the wire, in the server's own `@Pattern` shape
 * (AccountRequestBodies): parsing to a number here would round a figure the customer checks to the
 * shilling, and the same rule enforced in the same shape is what stops a submit bouncing off a 400.
 */

/** Unsigned: a withdrawal, a top-up or a transfer in moves money ONE way, named by the action. */
const AMOUNT = /^\d+(\.\d{1,2})?$/;
/** Signed: a correction may take money out as well as put it in. */
const SIGNED_AMOUNT = /^-?\d+(\.\d{1,2})?$/;
const AMOUNT_MESSAGE = 'An amount with at most two decimals, for example 25000.00';

const positiveAmount = z
  .string()
  .trim()
  .regex(AMOUNT, AMOUNT_MESSAGE)
  .refine((v) => Number(v) > 0, 'Must be more than zero');

/** The amount, and how it is paid (2026-10-28): mobile money, a bank transfer to a named account, or a cheque. */
export const withdrawalSchema = z
  .object({ amount: positiveAmount, ...payoutRouteFields })
  .superRefine(refineRoute);
export type WithdrawalValues = z.infer<typeof withdrawalSchema>;

export const adjustmentSchema = z.object({
  amount: z
    .string()
    .trim()
    .regex(SIGNED_AMOUNT, 'A signed amount with at most two decimals, for example -250.00')
    .refine((v) => Number(v) !== 0, 'An adjustment must move the balance by something'),
  reason: z.string().trim().min(1, 'An adjustment needs a reason').max(500),
});
export type AdjustmentValues = z.infer<typeof adjustmentSchema>;

const RATE = /^\d{1,2}(\.\d{1,4})?$/;

/**
 * Savings brought across from the old system at migration (2026-12-21): the balance there on migration day and the old
 * record it comes from. A fixed deposit also needs the day it started there and the rate agreed for its term; the
 * server checks the rest (not after today, not already matured).
 */
export function bringAcrossSchema(deposit: boolean) {
  return z
    .object({
      amount: positiveAmount,
      oldReference: z.string().trim().min(1, 'Name the old record, such as the old policy number').max(100),
      depositStartDate: z.string(),
      depositRatePercent: z.string().trim(),
    })
    .superRefine((v, ctx) => {
      if (!deposit) return;
      if (v.depositStartDate === '') {
        ctx.addIssue({ code: 'custom', path: ['depositStartDate'], message: 'The day the deposit started in the old system' });
      }
      if (!RATE.test(v.depositRatePercent) || Number(v.depositRatePercent) <= 0) {
        ctx.addIssue({ code: 'custom', path: ['depositRatePercent'], message: 'A rate above 0, for example 6.5' });
      }
    });
}
export type BringAcrossValues = z.infer<ReturnType<typeof bringAcrossSchema>>;
