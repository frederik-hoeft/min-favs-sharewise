import { FinancialRevision, isCanonicalUuid } from '@/core/finance/identifiers';
import type { EntityHistorySelection } from '@/core/finance/models';

/** Group routes, including detail pages addressed by query parameter for the static export. */
export const groupRoutes = {
  list: "/app/groups",
  create: "/app/groups/new",
  view: "/app/groups/view",
} as const;

export function financialHref(path: string, groupId: string, maxRevision?: FinancialRevision, extra?: Record<string, string>): string {
    const query = new URLSearchParams({ id: groupId, ...extra });
    if (maxRevision !== undefined) query.set('maxRevision', maxRevision.value);
    return `${path}?${query.toString()}`;
}
export function groupViewHref(groupId: string, maxRevision?: FinancialRevision): string {
    return financialHref(groupRoutes.view, groupId, maxRevision);
}

/** Entry from a group directory resolves the lifecycle-specific default view. */
export function groupEntryHref(groupId: string): string {
    return financialHref(groupRoutes.view, groupId, undefined, { entry: '1' });
}

/** An explicitly invalid bound must never fall back to an unbounded financial read. */
export function parseFinancialBound(query: Pick<URLSearchParams, "getAll">): FinancialRevision | undefined | null {
    const values = query.getAll('maxRevision');
    if (values.length === 0) return undefined;
    if (values.length !== 1) return null;
    try { return FinancialRevision.parse(values[0]); } catch { return null; }
}
export function parseEntityHistory(query: Pick<URLSearchParams, "getAll">): EntityHistorySelection | undefined | null {
    const expenses = query.getAll('expenseKey');
    const settlements = query.getAll('settlementKey');
    if (expenses.length + settlements.length === 0) return undefined;
    if (expenses.length + settlements.length !== 1) return null;
    const key = expenses[0] ?? settlements[0];
    return isCanonicalUuid(key) ? { subject: expenses.length ? 'expense' : 'settlement', key } : null;
}

export const financeRoutes = {
    expenses: groupRoutes.view,
    detail: `${groupRoutes.view}/expenses/detail`,
    create: `${groupRoutes.view}/expenses/new`,
    edit: `${groupRoutes.view}/expenses/edit`,
    settlements: `${groupRoutes.view}/settlements`,
    settlementDetail: `${groupRoutes.view}/settlements/detail`,
    settlementCreate: `${groupRoutes.view}/settlements/new`,
    settlementEdit: `${groupRoutes.view}/settlements/edit`,
    balances: `${groupRoutes.view}/balances`,
    history: `${groupRoutes.view}/history`,
} as const;
export type FinanceSection = 'expenses' | 'settlements' | 'balances' | 'history';
export function financeSection(path: string): FinanceSection {
    if (path === financeRoutes.settlements || path.startsWith(`${financeRoutes.settlements}/`)) return 'settlements';
    if (path === financeRoutes.balances) return 'balances';
    if (path === financeRoutes.history) return 'history';
    return 'expenses';
}
export function financeSectionHref(section: FinanceSection, groupId: string, maxRevision?: FinancialRevision): string {
    return financialHref(financeRoutes[section], groupId, maxRevision);
}
export function expenseDetailHref(groupId: string, expenseKey: string, maxRevision?: FinancialRevision): string {
    return financialHref(financeRoutes.detail, groupId, maxRevision, { expenseKey });
}
export function expenseCreateHref(groupId: string): string {
    return `${financeRoutes.create}?id=${encodeURIComponent(groupId)}`;
}
export function expenseEditHref(groupId: string, expenseKey: string): string {
    return `${financeRoutes.edit}?id=${encodeURIComponent(groupId)}&expenseKey=${encodeURIComponent(expenseKey)}`;
}

export function historyHref(groupId: string, maxRevision?: FinancialRevision, selection?: EntityHistorySelection, focus?: FinancialRevision): string {
    const extra: Record<string, string> = {};
    if (selection) extra[selection.subject === 'expense' ? 'expenseKey' : 'settlementKey'] = selection.key;
    if (focus !== undefined) extra.focusRevision = focus.value;
    return financialHref(financeRoutes.history, groupId, maxRevision, extra);
}

export function settlementDetailHref(groupId: string, settlementKey: string, maxRevision?: FinancialRevision): string {
    return financialHref(financeRoutes.settlementDetail, groupId, maxRevision, { settlementKey });
}
export function settlementCreateHref(groupId: string): string {
    return financialHref(financeRoutes.settlementCreate, groupId);
}
export function settlementEditHref(groupId: string, settlementKey: string): string {
    return financialHref(financeRoutes.settlementEdit, groupId, undefined, { settlementKey });
}
