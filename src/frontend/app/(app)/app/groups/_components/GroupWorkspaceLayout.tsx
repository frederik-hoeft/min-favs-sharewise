"use client";

import { assertUniqueBy } from '@/lib/collections';
import { Alert, Stack } from "@mantine/core";
import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { classifyGroupProblem, isGroupId, type GroupProblem, type GroupWorkspace } from "@/core/groups";
import { ApplicationShell } from "../../_components/ApplicationShell";
import { useShellAsideControls } from "../../_components/shell-aside-context";
import { appBreadcrumbs, groupRoutes, groupViewHref } from "../../_components/app-routes";
import { GroupWorkspaceContext, GroupAdmissionContext, GroupDraftGuardContext, FinancialSuccessContext, type FinancialSuccessNotice } from "./group-workspace-context";
import { InvitationManagement } from "./InvitationManagement";
import { GroupEditor } from "./GroupEditor";
import { GroupInformationPanel } from "./GroupInformationPanel";
import { GroupLoadingState, GroupProblemState } from "./GroupProblemState";
import { MemberActionConfirmation } from "./MemberActionConfirmation";
import { executeMembershipAction, type MembershipAction } from "./membership-actions";
import { useExclusiveOperation } from "@/lib/hooks/use-exclusive-operation";
import { useGroupsApi } from "@/app/use-groups-api";
import { useGroupDirectory } from "../../_components/group-directory-context";
import { useGroupResource } from "@/app/use-group-resource";
import { GroupWorkspaceHeader } from "./GroupWorkspaceHeader";
import { useUserProfiles } from "@/app/use-user-profiles";
import { FinancialWorkspace } from "../view/_components/FinancialWorkspace";
import { financialHref, parseFinancialBound } from "@/lib/navigation/group-routes";
import { disambiguateUserIds } from "@/components/participants/user-presentation";

/** Route composition owns the group resource; the shell has no Group Management dependency. */
export function GroupWorkspaceLayout({ children }: { children: ReactNode }) {
  const ids = useSearchParams().getAll("id");
  const id = ids[0];
  if (ids.length !== 1 || !isGroupId(id)) return <ApplicationShell><GroupProblemState problem={{ kind: "not_found" }} /></ApplicationShell>;
  return <GroupWorkspaceOwner key={id.toLowerCase()} groupId={id.toLowerCase()}>{children}</GroupWorkspaceOwner>;
}

function membershipFailureMessage(problem: GroupProblem): string {
  switch (problem.kind) {
    case "admin_required": return "You are no longer an admin of this group. No change was made.";
    case "member_not_found": return "That membership is no longer available. No change was made.";
    case "last_member": return "A group must retain at least one member.";
    case "last_administrator": return "A group must retain at least one admin.";
    case "self_role_change": return "You cannot change your own role.";
    case "invalid": return "The membership request was rejected.";
    default: return "The outcome of the membership change could not be confirmed. Review the current group before trying again.";
  }
}

function GroupWorkspaceOwner({ groupId, children }: { groupId: string; children: ReactNode }) {
  const api = useGroupsApi();
  const { reload: refreshDirectory } = useGroupDirectory();
  const path = usePathname();
  const router = useRouter();
  const load = useCallback(() => api.getWorkspace(groupId), [api, groupId]);
  const { state, reload, replace } = useGroupResource(load);
  useEffect(() => {
    if (state.status === "failed" && (state.problem.kind === "not_found" || state.problem.kind === "unauthenticated")) void refreshDirectory();
  }, [state, refreshDirectory]);
  const operation = useExclusiveOperation<"membership">();
  const { start: startAdmission } = useExclusiveOperation<"admission">();
  const [pageProblem, setPageProblem] = useState<GroupProblem | null>(null);
  const revalidateAdmission = useCallback(() => {
    startAdmission("admission", load, outcome => {
      if (outcome.status === "rejected") {
        const problem = classifyGroupProblem(outcome.error);
        if (problem.kind === "not_found" || problem.kind === "unauthenticated") { setPageProblem(problem); void refreshDirectory(); }
      }
      // A successful check confirms admission, but must not overwrite a newer roster or
      // remount the failed Finance resource (which would repeat its denial indefinitely).
    });
  }, [startAdmission, load, refreshDirectory]);
  const [view, setView] = useState<"overview" | "edit" | "invitations">("overview");
  const editing = view === "edit";
  const [confirmation, setConfirmation] = useState<{ action: MembershipAction; restoreFocus: () => void } | null>(null);
  const canceledFocus = useRef<(() => void) | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [left, setLeft] = useState(false);
  const query = useSearchParams().toString();
  const route = `${path}?${query}`;
  const maxRevision = useMemo(() => parseFinancialBound(new URLSearchParams(query)), [query]);
  const [noticeRoute, setNoticeRoute] = useState(route);
  const [financialNotice, setFinancialNotice] = useState<FinancialSuccessNotice | null>(null);
  // Retain feedback only for the intended destination, never for a later unrelated visit.
  if (route !== noticeRoute) {
    setNoticeRoute(route);
    if (maxRevision !== undefined || financialNotice?.href !== route) setFinancialNotice(null);
  }
  const draftGuards = useRef(new Set<() => boolean>());
  const registerDraftGuard = useCallback((guard: () => boolean) => {
    draftGuards.current.add(guard);
    return () => { draftGuards.current.delete(guard); };
  }, []);
  const mayLeaveDraft = () => [...draftGuards.current].every(guard => guard());
  useEffect(() => {
    const click = (event: MouseEvent) => {
      if (event.defaultPrevented || event.button !== 0 || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey || !(event.target instanceof Element)) return;
      const link = event.target.closest("a[href]");
      if (!(link instanceof HTMLAnchorElement) || (link.target && link.target !== "_self") || link.hasAttribute("download")) return;
      const next = new URL(link.href);
      if (next.pathname === location.pathname && next.search === location.search && next.origin === location.origin) return;
      if (![...draftGuards.current].every(guard => guard())) { event.preventDefault(); event.stopPropagation(); }
    };
    document.addEventListener("click", click, true);
    return () => document.removeEventListener("click", click, true);
  }, []);

  useEffect(() => {
    if (confirmation === null && canceledFocus.current) {
      canceledFocus.current();
      canceledFocus.current = null;
    }
  }, [confirmation]);
  const userIds = state.status === "ready" ? state.data.members.map(member => member.userId) : [];
  if (confirmation) userIds.push(confirmation.action.member.userId);
  const profiles = useUserProfiles(userIds);
  const secondaryIds = disambiguateUserIds(userIds);
  const status = notice ? <Alert variant="light" role="status">{notice}</Alert> : null;
  if (left) return <ApplicationShell><GroupLoadingState label="Returning to your groups…" /></ApplicationShell>;
  if (pageProblem) return <ApplicationShell><Stack>{status}<GroupProblemState problem={pageProblem} /></Stack></ApplicationShell>;
  if (state.status === "loading") return <ApplicationShell activeGroupId={groupId}><GroupLoadingState label="Loading group…" /></ApplicationShell>;
  if (state.status === "failed") return <ApplicationShell><Stack>{status}<GroupProblemState problem={state.problem} onRetry={() => void reload()} /></Stack></ApplicationShell>;
  const workspace = state.data;
  assertUniqueBy(workspace.members, member => member.id, 'Group membership controls');
  const group = workspace.group;
  const breadcrumbs = appBreadcrumbs(path).map(crumb => crumb.href === groupRoutes.view
    ? { label: group.name, href: groupViewHref(groupId, maxRevision ?? undefined) }
    : crumb.href.startsWith(`${groupRoutes.view}/`) ? { ...crumb, href: financialHref(crumb.href, groupId, maxRevision ?? undefined) } : crumb);

  function handleMetadataProblem(problem: GroupProblem) {
    setView("overview");
    if (problem.kind === "admin_required") {
      setNotice("You are no longer an admin of this group, so your changes were not saved.");
      void reload();
    } else { setPageProblem(problem); void refreshDirectory(); }
  }

  function confirmMembershipAction() {
    if (!confirmation || view !== "overview") return;
    const { action } = confirmation;
    operation.start("membership", () => executeMembershipAction(api, groupId, action), outcome => {
      setConfirmation(null);
      void refreshDirectory();
      if (outcome.status === "fulfilled") {
        if (action.kind === "leave") {
          // Do not keep private data visible while the navigation is in progress.
          setLeft(true);
          router.replace(groupRoutes.list);
          return;
        }
        setNotice("Membership updated.");
      } else {
        const problem = classifyGroupProblem(outcome.error);
        if (problem.kind === "not_found" || problem.kind === "unauthenticated") {
          setPageProblem(problem);
          return;
        }
        setNotice(membershipFailureMessage(problem));
      }
      // Rejections can reflect concurrent changes; an uncertain write may already have committed.
      // Reload rather than replay the command, and do not present the stale roster as current.
      void reload();
    });
  }

  return (
    <GroupWorkspaceContext.Provider value={workspace}>
    <GroupAdmissionContext.Provider value={revalidateAdmission}>
    <GroupDraftGuardContext.Provider value={registerDraftGuard}>
    <FinancialSuccessContext.Provider value={setFinancialNotice}>
      <ApplicationShell activeGroupId={groupId} breadcrumbs={breadcrumbs} aside={{
        label: "Group information",
        content: <GroupWorkspaceAside
          workspace={workspace}
          profiles={profiles}
          secondaryIds={secondaryIds}
          editing={view !== "overview"}
          busy={confirmation !== null || operation.pending !== null}
          onInvitations={() => {
            if (view !== "overview" || confirmation || operation.isRunning() || !mayLeaveDraft()) return;
            setNotice(null);
            setFinancialNotice(null);
            setView("invitations");
          }}
          onMemberAction={(action, restoreFocus) => {
            if (view !== "overview" || confirmation || operation.isRunning() || !mayLeaveDraft()) return;
            setNotice(null);
            setConfirmation({ action, restoreFocus });
          }}
        />,
      }}>
        <Stack gap="xl">
          <GroupWorkspaceHeader name={group.name} description={group.description}
            busy={confirmation !== null || operation.pending !== null}
            onEdit={group.callerRole === "admin" && view === "overview" ? () => {
              if (confirmation || operation.isRunning() || !mayLeaveDraft()) return;
              setNotice(null);
              setFinancialNotice(null);
              setView("edit");
            } : undefined} />
          {status}
          {view === "overview" && maxRevision === undefined && financialNotice?.href === route && <Alert variant="light" role="status">{financialNotice.message}</Alert>}
          {editing && group.callerRole === "admin" ? <GroupEditor
            group={group}
            onCancel={() => setView("overview")}
            onSaved={() => { setView("overview"); setNotice("Changes saved."); void refreshDirectory(); void reload(); }}
            onRefreshed={current => { replace(current); void refreshDirectory(); if (current.group.callerRole !== "admin") setView("overview"); }}
            onProblem={handleMetadataProblem}
          /> : view === "invitations" && group.callerRole === "admin" ? <InvitationManagement
            groupId={groupId}
            onClose={() => { setView("overview"); void reload(); }}
            onProblem={problem => {
              setView("overview");
              if (problem.kind === "admin_required") {
                setNotice("You are no longer an admin of this group.");
                void reload();
              } else { setPageProblem(problem); void refreshDirectory(); }
            }}
          /> : <FinancialWorkspace groupId={groupId} pathname={path} query={query} maxRevision={maxRevision}>{children}</FinancialWorkspace>}
        </Stack>
        {confirmation ? <MemberActionConfirmation
          action={confirmation.action}
          own={confirmation.action.member.id === workspace.callerMembershipId}
          profile={profiles.values.get(confirmation.action.member.userId)}
          secondaryId={secondaryIds.get(confirmation.action.member.userId)}
          pending={operation.pending !== null}
          onConfirm={confirmMembershipAction}
          onCancel={() => {
            if (operation.isRunning()) return;
            canceledFocus.current = confirmation.restoreFocus;
            setConfirmation(null);
          }}
        /> : null}
      </ApplicationShell>
    </FinancialSuccessContext.Provider>
    </GroupDraftGuardContext.Provider>
    </GroupAdmissionContext.Provider>
    </GroupWorkspaceContext.Provider>
  );
}

/** Integrates a shell-independent information panel with the shell's responsive disclosure. */
function GroupWorkspaceAside({ workspace, profiles, secondaryIds, editing, busy, onInvitations, onMemberAction }: {
  workspace: GroupWorkspace;
  profiles: ReturnType<typeof useUserProfiles>;
  secondaryIds: ReadonlyMap<string, string>;
  editing: boolean;
  busy: boolean;
  onInvitations: () => void;
  onMemberAction: (action: MembershipAction, restoreFocus: () => void) => void;
}) {
  const { dismiss, restoreFocus } = useShellAsideControls();
  return <GroupInformationPanel workspace={workspace} profiles={profiles} secondaryIds={secondaryIds} editing={editing} busy={busy}
    onInvitations={() => { dismiss(); onInvitations(); }}
    onMemberAction={(action, origin) => { dismiss(); onMemberAction(action, () => restoreFocus(origin)); }}
  />;
}
