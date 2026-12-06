import { ApiError } from '@/lib/api';

const domainProblems = {
    finance_invalid_revision: 400,
    finance_expense_not_found: 404,
    finance_group_not_ready: 409,
    finance_actor_not_ready: 409,
    finance_actor_inactive: 409,
    finance_group_not_open: 409,
    finance_expense_version_conflict: 409,
    finance_payer_required: 403,
    finance_aggregate_out_of_range: 500,
    finance_settlement_not_found: 404,
    finance_settlement_version_conflict: 409,
    finance_settlement_party_required: 403,
    finance_group_archived: 409,
    finance_group_revision_conflict: 409,
    finance_invalid_transition: 409,
    finance_group_unsettled: 409,
    finance_authority_unavailable: 503,
} as const;

type DomainProblem = keyof typeof domainProblems;
export type FinanceProblem = { readonly kind: DomainProblem | 'denied' | 'unavailable' | 'canceled'; readonly error?: ApiError }
    | { readonly kind: 'invalid'; readonly error: ApiError };

export function classifyFinanceProblem(error: unknown): FinanceProblem {
    if (!(error instanceof ApiError)) return { kind: 'unavailable' };
    const match = (Object.keys(domainProblems) as DomainProblem[]).find(code => error.code === code && error.status === domainProblems[code]);
    if (match) return { kind: match, error };
    if ([401, 403, 404].includes(error.status) || error.code === 'session_context_changed') return { kind: 'denied', error };
    if (error.status === 400) return { kind: 'invalid', error };
    if (error.code === 'request_aborted') return { kind: 'canceled', error };
    return { kind: 'unavailable', error };
}

/** Known domain rejection: the current financial admission/lifecycle must be refreshed before a new command. */
export function isFinanceEligibilityProblem(problem: FinanceProblem): boolean {
    return problem.kind === 'finance_actor_not_ready' || problem.kind === 'finance_actor_inactive' || problem.kind === 'finance_group_not_open' || problem.kind === 'finance_group_not_ready' || problem.kind === 'finance_group_archived';
}
