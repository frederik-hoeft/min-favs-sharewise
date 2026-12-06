"use client";

import { AppShell, AppShellAside, AppShellHeader, AppShellMain, AppShellNavbar, Container, Drawer, Paper, VisuallyHidden, useMantineTheme } from "@mantine/core";
import type { AppBreadcrumb } from "./app-routes";
import { useDisclosure, useMediaQuery } from "@mantine/hooks";
import { useCallback, useEffect, useId, useRef, useState, type ReactNode } from "react";
import { usePathname } from "next/navigation";
import Link from "next/link";
import { Brand } from "@/components/brand/Brand";
import { SkipLink } from "@/components/navigation/SkipLink";
import { ApplicationHeader } from "./ApplicationHeader";
import { AppNavigation } from "./AppNavigation";
import { ShellAsideControlsContext, type ShellAsideControls } from "./shell-aside-context";
import styles from "./ApplicationShell.module.scss";

export interface ShellAsideConfiguration {
  readonly label: string;
  readonly content: ReactNode;
  readonly width?: string | number;
}

interface ApplicationShellProps {
  readonly children: ReactNode;
  readonly breadcrumbs?: AppBreadcrumb[];
  readonly aside?: ShellAsideConfiguration;
  readonly activeGroupId?: string;
}

/** The application owns its shell geometry; public routes keep their separate floating layout. */
export function ApplicationShell({ children, breadcrumbs, aside, activeGroupId }: ApplicationShellProps) {
  const [mobileOpened, { toggle, close }] = useDisclosure(false);
  const [drawerOpened, { toggle: toggleDrawer, close: closeAside }] = useDisclosure(false);
  const [desktopAsideOpened, { toggle: toggleDesktopAside }] = useDisclosure(true);
  const asideId = useId();
  const [expandedForPath, setExpandedForPath] = useState<string | null>(null);
  const [suppressRailHover, setSuppressRailHover] = useState(false);
  const asideToggle = useRef<HTMLButtonElement>(null);
  const registerAsideTrigger = useCallback((element: HTMLButtonElement | null) => { asideToggle.current = element; }, []);
  const main = useRef<HTMLElement>(null);
  const pathname = usePathname();
  const railExpanded = expandedForPath === pathname;
  const { breakpoints } = useMantineTheme();
  const desktop = useMediaQuery(`(min-width: ${breakpoints.sm})`);

  const wide = useMediaQuery(`(min-width: ${breakpoints.lg})`);

  useEffect(() => {
    close();
    closeAside();
  }, [pathname, close, closeAside]);

  useEffect(() => { if (wide) closeAside(); }, [wide, closeAside]);

  useEffect(() => {
    if (desktop) close();
  }, [desktop, close]);

  const restoreAsideFocus = useCallback((origin: HTMLElement | null) => {
    // Drawer content may still be connected during its exit transition. Never restore focus there.
    const destination = origin?.isConnected && !origin.hasAttribute("disabled") && !origin.closest('[role="dialog"]') ? origin : asideToggle.current ?? main.current;
    destination?.focus({ preventScroll: true });
  }, []);
  const asideControls: ShellAsideControls = {
    expanded: wide ? desktopAsideOpened : drawerOpened,
    modal: !wide,
    panelId: asideId,
    registerTrigger: registerAsideTrigger,
    toggle: () => { if (wide) toggleDesktopAside(); else { close(); toggleDrawer(); } },
    dismiss: closeAside,
    restoreFocus: restoreAsideFocus,
  };

  function dismissRail() {
    setExpandedForPath(null);
    // A pointer can remain over the rail after navigation. Do not immediately
    // re-expand until it leaves and enters again (or keyboard focus returns).
    setSuppressRailHover(true);
  }

  return (
    <ShellAsideControlsContext.Provider value={aside ? asideControls : null}>
      <SkipLink href="#app-main" />
      <AppShell
        layout="alt"
        padding={0}
        withBorder={false}
        header={{ height: "var(--sw-app-header-height)" }}
        aside={aside ? { width: aside.width ?? "21rem", breakpoint: "lg", collapsed: { mobile: true, desktop: !desktopAsideOpened } } : undefined}
        navbar={{ width: { sm: "var(--sw-app-navbar-rail-width)", lg: "var(--sw-app-navbar-width)" }, breakpoint: "sm", collapsed: { mobile: true } }}
      >
        <AppShellHeader className={styles.header} withBorder={false}>
          <ApplicationHeader opened={mobileOpened} breadcrumbs={breadcrumbs} toggleNavigation={() => { closeAside(); toggle(); }} />
        </AppShellHeader>
        <AppShellNavbar className={styles.navbar} withBorder={false} aria-label="Workspace navigation">
          <Paper
            radius={0}
            withBorder={false}
            className={styles.navSurface}
            data-expanded={railExpanded}
            onPointerEnter={(event) => {
              if (event.pointerType === "mouse" && !suppressRailHover) setExpandedForPath(pathname);
            }}
            onPointerLeave={() => {
              setExpandedForPath(null);
              setSuppressRailHover(false);
            }}
            onFocusCapture={() => {
              setSuppressRailHover(false);
              setExpandedForPath(pathname);
            }}
            onBlur={(event) => {
              if (!event.currentTarget.contains(event.relatedTarget)) setExpandedForPath(null);
            }}
          >
            <div className={styles.navBrand}>
              <Link href="/app/groups" className={styles.brandLink} aria-label="ShareWise workspace" onClick={dismissRail}>
                <span className={styles.fullBrand}><Brand /></span>
                <span className={styles.railBrand}><Brand symbolOnly /></span>
              </Link>
            </div>
            <div className={styles.navLinks}>
              <AppNavigation rail activeGroupId={activeGroupId} onNavigate={dismissRail} />
            </div>
          </Paper>
        </AppShellNavbar>
        <AppShellMain ref={main} id="app-main" tabIndex={-1}>
          <Container size="content" className={styles.mainContent}>
            {children}
          </Container>
        </AppShellMain>
        {aside && wide && desktopAsideOpened ? <AppShellAside id={asideId} className={styles.aside} aria-label={aside.label}>{aside.content}</AppShellAside> : null}
      </AppShell>
      {aside && !wide ? <Drawer id={asideId} opened={drawerOpened} onClose={closeAside} position="right" size="min(23rem, 100vw)" title={aside.label} closeButtonProps={{ "aria-label": `Close ${aside.label.toLowerCase()}` }} overlayProps={{ backgroundOpacity: 0.55, blur: 2 }} classNames={{ content: styles.mobileDrawerContent, header: styles.mobileDrawerHeader }}>
        {aside.content}
      </Drawer> : null}
      <Drawer
        opened={mobileOpened}
        onClose={close}
        position="left"
        size="min(19rem, 90vw)"
        id="mobile-app-navigation"
        title={
          <>
            <span aria-hidden="true"><Brand /></span>
            <VisuallyHidden>Workspace navigation</VisuallyHidden>
          </>
        }
        closeButtonProps={{ "aria-label": "Close workspace navigation" }}
        overlayProps={{ backgroundOpacity: 0.55, blur: 2 }}
        classNames={{
          content: styles.mobileDrawerContent,
          header: styles.mobileDrawerHeader,
          body: styles.mobileDrawerBody,
        }}
      >
        <nav aria-label="Mobile workspace navigation">
          <AppNavigation activeGroupId={activeGroupId} onNavigate={close} />
        </nav>
      </Drawer>
    </ShellAsideControlsContext.Provider>
  );
}
