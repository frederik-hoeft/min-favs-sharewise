"use client";

import { createContext, useContext, type RefCallback } from "react";

export interface ShellAsideControls {
  readonly expanded: boolean;
  readonly modal: boolean;
  readonly panelId: string;
  readonly registerTrigger: RefCallback<HTMLButtonElement>;
  toggle: () => void;
  /** Dismiss the transient Drawer before a center action; keep the desktop aside open. */
  dismiss: () => void;
  /** Return focus to the origin, or to the disclosure/main region if it is no longer mounted. */
  restoreFocus: (origin: HTMLElement | null) => void;
}

export const ShellAsideControlsContext = createContext<ShellAsideControls | null>(null);

/** The center trigger and information panel share the shell-owned responsive disclosure. */
export function useShellAsideControls(): ShellAsideControls {
  const controls = useContext(ShellAsideControlsContext);
  if (!controls) throw new Error("ApplicationShell aside is missing");
  return controls;
}
