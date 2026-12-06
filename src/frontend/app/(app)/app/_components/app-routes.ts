import { groupRoutes, financeRoutes } from "@/lib/navigation/group-routes";
export { groupRoutes, groupViewHref, groupEntryHref } from "@/lib/navigation/group-routes";

const groupsRoute = { href: groupRoutes.list, label: "Groups" } as const;

export const accountRoute = { href: "/app/account", label: "Account" } as const;

/** Labels for nested routes that have no navigation entry of their own. */
const nestedRouteLabels: ReadonlyArray<{ href: string; label: string }> = [
  { href: groupRoutes.create, label: "New group" },
  { href: groupRoutes.view, label: "Group" },
  { href: financeRoutes.detail, label: "Expense details" },
  { href: financeRoutes.create, label: "New expense" },
  { href: financeRoutes.edit, label: "Correct expense" },
  { href: financeRoutes.settlements, label: "Settlements" },
  { href: financeRoutes.settlementDetail, label: "Settlement details" },
  { href: financeRoutes.settlementCreate, label: "Record settlement" },
  { href: financeRoutes.settlementEdit, label: "Correct settlement" },
  { href: financeRoutes.balances, label: "Balances" },
  { href: financeRoutes.history, label: "History" },
];

export type AppBreadcrumb = { href: string; label: string };

/** Groups is the application index, including for account and nested group routes. */
export function appBreadcrumbs(pathname: string): AppBreadcrumb[] {
  const segments = pathname.split("/").filter(Boolean);
  const crumbs: AppBreadcrumb[] = [groupsRoute];
  if (segments[0] !== "app") return crumbs;

  let href = "/app";
  for (const segment of segments.slice(1)) {
    href += `/${segment}`;
    if (href === groupRoutes.list || href === `${groupRoutes.view}/expenses`) continue;
    const known = [accountRoute, ...nestedRouteLabels].find((route) => route.href === href);
    const label = known?.label ?? segment.replace(/[-_]+/g, " ").replace(/\b\w/g, (char) => char.toUpperCase());
    crumbs.push({ href, label });
  }
  return crumbs;
}
