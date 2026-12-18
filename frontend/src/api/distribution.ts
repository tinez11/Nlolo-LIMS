import { del, get, post, put } from '@/lib/http';
import type { components as DistributionComponents } from '@/types/api/distribution';
import type { MutationAttempt } from '@/lib/idempotency';
import type {
  AgentView,
  CommissionAccrualView,
  CommissionPlanView,
  FormulaCommissionView,
  CommissionStatementView,
  CreateCommissionPlanRequest,
  LicenseStatus,
  OnboardAgentRequest,
  Page,
  RequestPayoutRequest,
} from './types';

/**
 * Distribution (agents/commissions) read/write surface.
 *
 * `GET /agents` (added in M13) is a real paged list, staff-only. Before it, an
 * agent was reachable only by an id you already held: the response of onboarding
 * it, or a policy's own `agentOfRecordId` (surfaced on `PolicyView`, unlike
 * underwriting's `underwritingCaseId` which the wire DTO drops entirely --
 * confirmed by reading `PolicyResponseDto` directly).
 */

export interface AgentSearchParams {
  /** Case-insensitive substring match against LICENCE NUMBER. */
  q?: string;
  status?: LicenseStatus;
  /**
   * "Is this client also an agent." Supplying it IGNORES `q` and `status`
   * server-side -- looking up one party is a different question from searching the
   * register, and combining them would let a caller believe it had searched.
   */
  partyId?: string;
  page?: number;
  pageSize?: number;
}

const DEFAULT_PAGE_SIZE = 20;
const MAX_PAGE_SIZE = 100;

/**
 * `GET /agents` -- staff only, tenant-scoped, paged.
 *
 * `q` matches the licence number, NOT a name: an agent has no name in the
 * distribution context. The person's name lives in `party`, reached through
 * `partyId`, so a name column here would need a second call per row.
 */
export async function listAgents(params: AgentSearchParams = {}): Promise<Page<AgentView>> {
  const page = params.page ?? 0;
  const pageSize = Math.min(params.pageSize ?? DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE);

  const body = await get<{
    items?: AgentView[];
    page?: { page?: number; pageSize?: number; totalElements?: number };
  }>('/agents', {
    params: {
      ...(params.q ? { q: params.q } : {}),
      ...(params.status ? { status: params.status } : {}),
      ...(params.partyId ? { partyId: params.partyId } : {}),
      page,
      pageSize,
    },
  });

  return {
    items: body.items ?? [],
    page: {
      page: body.page?.page ?? page,
      pageSize: body.page?.pageSize ?? pageSize,
      totalElements: body.page?.totalElements ?? 0,
    },
  };
}

/** `POST /agents` -- staff FINANCE_OFFICER/ADMIN only. Idempotency-Key is
 *  hard-required (a 400 without it) -- see lib/idempotency.ts's REQUIRED list. */
export function onboardAgent(
  request: OnboardAgentRequest,
  attempt: MutationAttempt,
): Promise<AgentView> {
  return post<AgentView>('/agents', request, { headers: attempt.headers() });
}

export function getAgent(agentId: string): Promise<AgentView> {
  return get<AgentView>(`/agents/${encodeURIComponent(agentId)}`);
}

export type AgentNameView = DistributionComponents['schemas']['AgentName'];

/** Who an agent is -- client record and licence only -- for staff who may not read the agent register (2026-11-14). */
export function getAgentName(agentId: string): Promise<AgentNameView> {
  return get<AgentNameView>(`/agents/${encodeURIComponent(agentId)}/name`);
}

/**
 * `GET /agents/me` -- agents-realm only. Resolves the caller's own agentId
 * from its `party_id` claim -- there is no `agentId` claim, and the `GET /agents`
 * list is staff-only, so this remains the only way an agent discovers its own
 * record.
 */
export function getOwnAgent(): Promise<AgentView> {
  return get<AgentView>('/agents/me');
}

/** One row of `GET /agents/me/team`. Typed here rather than in `api/types.ts`, which this work leaves alone. */
export type AgentTeamMember = DistributionComponents['schemas']['AgentTeamMember'];

/**
 * `GET /agents/me/team` -- agents realm only. The caller's own agent record(s) first, then everyone
 * below them in the hierarchy. Scoped by the server from the token; the console never filters it, and
 * a row here grants nothing -- each agent's figures are still access-checked when read.
 */
export function getOwnTeam(): Promise<AgentTeamMember[]> {
  return get<AgentTeamMember[]>('/agents/me/team');
}

export type AgentSupervisor = DistributionComponents['schemas']['AgentSupervisor'];

/** `GET /agents/me/supervisor` -- agents-realm only: who the caller reports to. Null at the top (204). */
export async function getOwnSupervisor(): Promise<AgentSupervisor | null> {
  const supervisor = await get<AgentSupervisor | ''>('/agents/me/supervisor');
  return supervisor || null;
}

/**
 * `POST /agents/{n}/suspend` -- staff FINANCE_OFFICER/ADMIN only.
 * `AgentProfile.setLicenseStatus` existed with no caller anywhere on the
 * platform until this endpoint. 409s unless the agent is currently ACTIVE.
 */
export function suspendAgent(agentId: string): Promise<AgentView> {
  return post<AgentView>(`/agents/${encodeURIComponent(agentId)}/suspend`);
}

/** `PUT /agents/{n}/placement` -- staff FINANCE_OFFICER/ADMIN (IFRS 17 I2): the channel the agent sells through and
 *  the branch it sells from. Cases opened afterwards take the new defaults; issued policies never change. */
export function updateAgentPlacement(agentId: string, salesChannel: string, homeBranch: string): Promise<AgentView> {
  return put<AgentView>(`/agents/${encodeURIComponent(agentId)}/placement`, { salesChannel, homeBranch });
}

/** `POST /agents/{n}/reactivate` -- staff FINANCE_OFFICER/ADMIN only. 409s
 *  unless the agent is currently SUSPENDED (an EXPIRED agent is not
 *  reactivated through this endpoint -- expiry is calendar-driven). */
export function reactivateAgent(agentId: string): Promise<AgentView> {
  return post<AgentView>(`/agents/${encodeURIComponent(agentId)}/reactivate`);
}

/**
 * Resolves the agent's own assigned plan if it has one, otherwise the
 * product's ACTIVE plan. A genuine 404 means neither applies yet -- not an
 * error state, the caller's cue to offer creating one.
 */
export function getApplicablePlan(agentId: string, productId: string): Promise<CommissionPlanView> {
  return get<CommissionPlanView>(`/agents/${encodeURIComponent(agentId)}/commission-plan`, {
    params: { productId },
  });
}

/**
 * `GET /commission-plans/education-formula` (2026-12-18): an education-formula product's commission rates. Its agents
 * are paid what the premium priced, so no plan applies to it. Null for any other product (a 404).
 */
export async function getFormulaCommission(productId: string): Promise<FormulaCommissionView | null> {
  try {
    return await get<FormulaCommissionView>('/commission-plans/education-formula', { params: { productId } });
  } catch (error) {
    if (typeof error === 'object' && error !== null && (error as { kind?: string }).kind === 'notFound') return null;
    throw error;
  }
}

/** `POST /commission-plans` -- staff FINANCE_OFFICER/ADMIN only. Hangs off a
 *  PRODUCT, not an agent (Di1's own aggregate boundary) -- no agentId in the
 *  path or body. */
export function createCommissionPlan(
  request: CreateCommissionPlanRequest,
): Promise<CommissionPlanView> {
  return post<CommissionPlanView>('/commission-plans', request);
}

/** `GET /commission-plans/proposed` -- plans and agent rates waiting for a second person, oldest first (finding 190). */
export function listProposedCommissionPlans(): Promise<CommissionPlanView[]> {
  return get<CommissionPlanView[]>('/commission-plans/proposed');
}

/** Approve (reason null) or reject (with the reason) a proposed plan -- commission.approve. */
export function decideCommissionPlan(planId: string, rejectReason: string | null): Promise<CommissionPlanView> {
  const id = encodeURIComponent(planId);
  return rejectReason === null
    ? post<CommissionPlanView>(`/commission-plans/${id}/approval`, {})
    : post<CommissionPlanView>(`/commission-plans/${id}/rejection`, { reason: rejectReason });
}

/** `period` is `YYYY-MM`. A bare array -- no pager, same shape as products'
 *  catalog listing. */
export function listCommissionStatements(
  agentId: string,
  period?: string,
): Promise<CommissionStatementView[]> {
  return get<CommissionStatementView[]>(
    `/agents/${encodeURIComponent(agentId)}/commission-statements`,
    period ? { params: { period } } : undefined,
  );
}

/**
 * `PUT /agents/{id}/commission-rate` -- FINANCE_OFFICER/ADMIN. The percentage of premium this
 * agent earns, as typed ("12.5" is 12.5%); stored as a plan attached to the agent. On credit life
 * the rate is agreed per lender. Forward only.
 */
export function setCommissionRate(agentId: string, productId: string, ratePercent: string): Promise<CommissionPlanView> {
  return put<CommissionPlanView>(`/agents/${encodeURIComponent(agentId)}/commission-rate`, {
    productId,
    ratePercent,
  });
}

/** `GET /commission-accruals?policyNumber=` -- staff. What one policy has earned, and clawed back. */
/**
 * `POST /commission-accruals/{accrualId}/correction` -- agents.manage (2026-11-12, finance finding 187 / D8): the
 * wrong accrual reversed in full and the right amount booked, with the reason. Once per accrual.
 */
export function correctAccrual(accrualId: string, amount: string, reason: string): Promise<CommissionAccrualView[]> {
  return post<CommissionAccrualView[]>(`/commission-accruals/${encodeURIComponent(accrualId)}/correction`,
    { amount, reason });
}

export function listPolicyAccruals(policyNumber: string): Promise<CommissionAccrualView[]> {
  return get<CommissionAccrualView[]>('/commission-accruals', { params: { policyNumber } });
}

export function listAccruals(agentId: string, statementId: string): Promise<CommissionAccrualView[]> {
  return get<CommissionAccrualView[]>(
    `/agents/${encodeURIComponent(agentId)}/commission-statements/${encodeURIComponent(statementId)}/accruals`,
  );
}

/**
 * `POST .../payout` -- staff FINANCE_OFFICER/ADMIN only. Idempotency-Key is
 * hard-required. Only valid from CLOSED or PAYOUT_FAILED -- a statement still
 * OPEN (the monthly close sweep has not run yet) genuinely 409s, not a
 * client-side guess at the rule.
 */
/**
 * Release (reason null) or refuse (with the reason) a commission payout -- payouts.approve, money movement step 4.
 * Releasing asks payment to pay the net (202); refusing returns the statement to CLOSED.
 */
export function decideCommissionPayout(statementId: string, refuseReason: string | null): Promise<CommissionStatementView> {
  const id = encodeURIComponent(statementId);
  return refuseReason === null
    ? post<CommissionStatementView>(`/commission-statements/${id}/payout-approval`, {})
    : post<CommissionStatementView>(`/commission-statements/${id}/payout-refusal`, { reason: refuseReason });
}

export function requestPayout(
  agentId: string,
  statementId: string,
  request: RequestPayoutRequest,
  attempt: MutationAttempt,
): Promise<void> {
  return post<void>(
    `/agents/${encodeURIComponent(agentId)}/commission-statements/${encodeURIComponent(statementId)}/payout`,
    request,
    { headers: attempt.headers() },
  );
}

// ---- An agent's login to the agent console (2026-10-28) ----

export type AgentLoginView = DistributionComponents['schemas']['AgentLoginView'];
export type AgentLoginIssued = DistributionComponents['schemas']['AgentLoginIssued'];

/** `GET /agents/{agentId}/login` -- agents.view. NONE until someone gives one. */
export function getAgentLogin(agentId: string): Promise<AgentLoginView> {
  return get<AgentLoginView>(`/agents/${encodeURIComponent(agentId)}/login`);
}

/** `POST /agents/{agentId}/login` -- agents.manage. Creates the login, or opens a closed one, and sends a password. */
export function giveAgentLogin(agentId: string): Promise<AgentLoginIssued> {
  return post<AgentLoginIssued>(`/agents/${encodeURIComponent(agentId)}/login`, {});
}

/** `POST /agents/{agentId}/login/password` -- agents.manage. A new password for an open login. */
export function sendAgentPassword(agentId: string): Promise<AgentLoginIssued> {
  return post<AgentLoginIssued>(`/agents/${encodeURIComponent(agentId)}/login/password`, {});
}

/** `DELETE /agents/{agentId}/login` -- agents.manage. Closes it and signs the agent out everywhere. */
export function closeAgentLogin(agentId: string): Promise<AgentLoginView> {
  return del<AgentLoginView>(`/agents/${encodeURIComponent(agentId)}/login`);
}
