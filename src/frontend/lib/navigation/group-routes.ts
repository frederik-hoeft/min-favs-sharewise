/** Group routes, including detail pages addressed by query parameter for the static export. */
export const groupRoutes = {
  list: "/app/groups",
  create: "/app/groups/new",
  view: "/app/groups/view",
} as const;

export function groupViewHref(groupId: string): string {
  return `${groupRoutes.view}?id=${encodeURIComponent(groupId)}`;
}

export const financeRoutes = {
    expenses: groupRoutes.view,
    detail: `${groupRoutes.view}/expenses/detail`,
    create: `${groupRoutes.view}/expenses/new`,
    edit: `${groupRoutes.view}/expenses/edit`,
    balances: `${groupRoutes.view}/balances`,
    history: `${groupRoutes.view}/history`,
} as const;
export type FinanceSection = 'expenses' | 'balances' | 'history';
export function financeSection(path: string): FinanceSection {
    if (path === financeRoutes.balances) return 'balances';
    if (path === financeRoutes.history) return 'history';
    return 'expenses';
}
export function financeSectionHref(section: FinanceSection, groupId: string): string {
    return `${financeRoutes[section]}?id=${encodeURIComponent(groupId)}`;
}
export function expenseDetailHref(groupId: string, expenseKey: string): string {
    return `${financeRoutes.detail}?id=${encodeURIComponent(groupId)}&expenseKey=${encodeURIComponent(expenseKey)}`;
}
export function expenseCreateHref(groupId: string): string {
    return `${financeRoutes.create}?id=${encodeURIComponent(groupId)}`;
}
export function expenseEditHref(groupId: string, expenseKey: string): string {
    return `${financeRoutes.edit}?id=${encodeURIComponent(groupId)}&expenseKey=${encodeURIComponent(expenseKey)}`;
}
