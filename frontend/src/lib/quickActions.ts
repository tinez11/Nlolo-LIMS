import {
  ArrowDownToLine, BadgeCheck, Banknote, ClipboardPlus, FilePlus2, HandCoins, Landmark, Pencil, Play, RotateCcw, Send, Users,
} from 'lucide-react';
import { can, canAny } from '@/auth/access';
import type { QuickAction } from '@/components/QuickActions';
import { claimableStatus } from '@/lib/policyCapacity';

const enc = encodeURIComponent;

/**
 * A policy that has ended for good (2026-11-10, the user, on a policy closed by a settled death claim still offering
 * Deposit and Change beneficiaries). Nothing more is paid into it, nobody is named on it, nothing is lent against it.
 * LAPSED and SUSPENDED are not here: either can come back, and a payment is how a lapse is cured.
 */
const CLOSED_FOR_GOOD = new Set(['SURRENDERED', 'MATURED', 'EXPIRED', 'NOT_TAKEN_UP', 'CANCELLED_FREE_LOOK', 'ANNUITY_ENDED']);

/** Who may take a deposit on the one Deposit page: record money received, or ask a phone for it (2026-11-07). */
const DEPOSIT_PERMISSIONS = ['collections.manage', 'policies.service', 'accounts.transact'];

/**
 * The everyday acts on a person or group, for staff (2026-11-04, the user: find someone, see your actions, skip the
 * clicking). Only what this person's permissions allow; each opens the page that does it, the client filled in.
 *
 * @param onlyPolicy their one policy, when they hold exactly one: a payment is then recorded against it directly
 */
export function clientActions(client: { partyId: string; kycStatus?: string | null | undefined; partyType?: string | null | undefined },
  onlyPolicy?: string | null): QuickAction[] {
  const id = enc(client.partyId);
  const actions: QuickAction[] = [];
  if (can('claims.register')) {
    actions.push({ label: 'Register a claim', to: `/staff/claims/new?claimant=${id}`, icon: ClipboardPlus });
  }
  if (can('underwriting.propose')) {
    actions.push({ label: 'New case', to: `/staff/underwriting/new?applicant=${id}`, icon: FilePlus2 });
  }
  if (canAny(...DEPOSIT_PERMISSIONS)) {
    actions.push({
      label: 'Deposit',
      to: onlyPolicy ? `/staff/receipts/new?policy=${enc(onlyPolicy)}&from=policy` : `/staff/parties/${id}?tab=policies`,
      icon: HandCoins,
    });
  }
  if (can('clients.kyc') && client.kycStatus === 'PENDING') {
    actions.push({ label: 'Verify KYC', to: `/staff/parties/${id}?tab=kyc`, icon: BadgeCheck });
  }
  if (can('clients.portal') && client.partyType === 'INDIVIDUAL') {
    actions.push({ label: 'Invite to portal', to: `/staff/parties/${id}?tab=portal`, icon: Send });
  }
  if (can('clients.edit')) {
    actions.push({ label: 'Correct details', to: `/staff/parties/${id}/edit`, icon: Pencil });
  }
  return actions;
}

/** Policy.canSurrender. */
const SURRENDERABLE = ['ACTIVE', 'REINSTATED', 'PAID_UP', 'LAPSED'];

/**
 * The everyday acts on one policy, for staff. `tabs` is the policy page's own tabs, so a button is offered only where
 * the policy has the part it opens -- no Account button on a term policy.
 */
export function policyActions(policy: {
  policyNumber: string;
  policyholderPartyId?: string | null | undefined;
  status?: string | null | undefined;
  productCategory?: string | null | undefined;
  portfolioCode?: string | null | undefined;
  premiumFrequency?: string | null | undefined;
}, tabs: readonly string[], valuePanel: boolean): QuickAction[] {
  const n = enc(policy.policyNumber);
  // A fixed deposit takes its one payment while proposed, then nothing more: no top-ups, no withdrawals, only the
  // surrender that closes it early (2026-12-19 savings review -- both buttons led nowhere on a running deposit).
  const runningDeposit = policy.portfolioCode === 'DEP' && policy.status !== 'PROPOSED';
  const here = `/staff/policies/${n}`;
  const actions: QuickAction[] = [];
  // Only where the server would take it (claimableStatus): never on an offer not yet on cover.
  if (can('claims.register') && claimableStatus(policy.status, policy.productCategory)) {
    // The holder files on their own policy, and on credit life the lender is the only claimant there is. On a group
    // scheme the holder is the employer, who is not owed a member's death benefit, so nobody is filled in.
    const claimant = policy.policyholderPartyId && policy.productCategory !== 'GROUP_LIFE'
      ? `&claimant=${enc(policy.policyholderPartyId)}` : '';
    actions.push({ label: 'Register a claim', to: `/staff/claims/new?policy=${n}${claimant}`, icon: ClipboardPlus });
  }
  // A closed policy keeps only what looks back: a claim for an event while it was on cover, above, and its documents.
  const open = !CLOSED_FOR_GOOD.has(policy.status ?? '');
  // One Deposit (2026-11-07, the user): every method on one page -- finance records money received, servicing asks a
  // phone for it. "Request payment" went with it.
  if (open && !runningDeposit && canAny(...DEPOSIT_PERMISSIONS)) {
    // A paid single-premium account owes no premium, so what comes in is savings: the page opens on that, as the
    // Account tab's own Deposit did before it went (2026-12-19 savings review).
    const savings = tabs.includes('account') && policy.premiumFrequency === 'SINGLE' && policy.status !== 'PROPOSED';
    actions.push({
      label: 'Deposit',
      to: `/staff/receipts/new?${savings ? 'for=SAVINGS&' : ''}policy=${n}&from=policy`,
      icon: HandCoins,
    });
  }
  if (open && can('policies.service') && tabs.includes('beneficiaries')) {
    actions.push({ label: 'Change beneficiaries', to: `${here}?tab=beneficiaries`, icon: Users });
  }
  if (open && !runningDeposit && can('accounts.transact') && tabs.includes('account')) {
    actions.push({ label: 'Withdraw', to: `${here}?tab=account`, icon: ArrowDownToLine });
  }
  if (open && can('loans.manage') && tabs.includes('loans')) {
    actions.push({ label: 'Loan', to: `${here}?tab=loans`, icon: Landmark });
  }
  if (valuePanel && SURRENDERABLE.includes(policy.status ?? '') && canAny('policies.surrender', 'policies.surrender-approve')) {
    actions.push({ label: 'Surrender', to: `${here}?focus=value`, icon: Banknote });
  }
  // Named as the Lifecycle panel names its act, and only where it has one. Suspend is left to the panel: whether a kind
  // of policy may be suspended at all is reference data read there.
  if (can('policies.status') && policy.status === 'SUSPENDED') {
    actions.push({ label: 'Resume', to: `${here}?focus=lifecycle`, icon: Play });
  }
  if (can('policies.status') && policy.status === 'LAPSED') {
    actions.push({ label: 'Reinstate', to: `${here}?focus=lifecycle`, icon: RotateCcw });
  }
  return actions;
}
