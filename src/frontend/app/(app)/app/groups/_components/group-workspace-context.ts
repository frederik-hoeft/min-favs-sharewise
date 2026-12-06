"use client";

import { createContext, useCallback, useContext, useEffect } from "react";
import type { GroupWorkspace } from "@/core/groups";

export const GroupWorkspaceContext = createContext<GroupWorkspace | null>(null);

/** Read the authorized workspace snapshot from a descendant group page without a second request. */
export function useGroupWorkspace(): GroupWorkspace {
  const workspace = useContext(GroupWorkspaceContext);
  if (!workspace) throw new Error("GroupWorkspaceLayout is missing");
  return workspace;
}

/** A Finance admission denial can ask Group Management to verify its own boundary. */
export const GroupAdmissionContext = createContext<(() => void) | null>(null);
export function useGroupAdmissionRevalidation(): () => void {
  const revalidate = useContext(GroupAdmissionContext);
  if (!revalidate) throw new Error("GroupWorkspaceLayout is missing");
  return revalidate;
}

/** Register the active Finance draft's guard for both shell links and Group aside actions. */
export const GroupDraftGuardContext = createContext<((guard: () => boolean) => () => void) | null>(null);
export function useGroupDraftGuard(dirty: boolean, busy: boolean, message = "Discard unsaved expense changes?"): () => boolean {
  const register = useContext(GroupDraftGuardContext);
  if (!register) throw new Error("GroupWorkspaceLayout is missing");
  const confirmLeave = useCallback(() => !busy && (!dirty || window.confirm(message)), [dirty, busy, message]);
  useEffect(() => register(confirmLeave), [register, confirmLeave]);
  useEffect(() => {
    if (!dirty && !busy) return;
    const beforeUnload = (event: BeforeUnloadEvent) => { event.preventDefault(); event.returnValue = ""; };
    window.addEventListener("beforeunload", beforeUnload);
    return () => window.removeEventListener("beforeunload", beforeUnload);
  }, [dirty, busy]);
  return confirmLeave;
}

/** Presentation-only feedback for an intentional navigation after a successful command. */
export interface FinancialSuccessNotice { readonly href: string; readonly message: string }
export const FinancialSuccessContext = createContext<((notice: FinancialSuccessNotice) => void) | null>(null);
export function usePublishFinancialSuccess() {
  const publish = useContext(FinancialSuccessContext);
  if (!publish) throw new Error("GroupWorkspaceLayout is missing");
  return publish;
}
