import { act, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { DEFAULT_THEME } from "@mantine/core";
import axe from "axe-core";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { theme, cssVariablesResolver } from "@/lib/theme";
import AppLayout from "@/app/(app)/app/layout";
import StandardLayout from "@/app/(app)/app/(standard)/layout";
import { IdentityProvider } from "@/app/identity-provider";
import { createIdentityRuntime, type IdentityRuntime } from "@/core/identity";
import { accountRoute, appBreadcrumbs } from "@/app/(app)/app/_components/app-routes";
import { financeRoutes } from "@/lib/navigation/group-routes";
import { TestProviders } from "./support/TestProviders";
import { deferred, json, summary, GROUP_ID } from "./groups/support";
import { GroupsOverview } from "@/app/(app)/app/groups/_components/GroupsOverview";
import { AppIndexRedirect } from "@/app/(app)/app/_components/AppIndexRedirect";
import { type ReactNode } from "react";
import { authenticationResponse, SESSION_TWO } from "./identity/support";

const replace = vi.fn();
let pathname = "/app/groups";
let searchParams: URLSearchParams | null = null;
vi.mock("next/navigation", async (importOriginal) => ({
  ...await importOriginal<typeof import("next/navigation")>(),
  usePathname: () => pathname,
  useSearchParams: () => searchParams,
  useRouter: () => ({ replace }),
}));

const appRuntimes: IdentityRuntime[] = [];

function renderApp(children: ReactNode = <h1>Workspace content</h1>) {
  const fetchImpl = vi.fn<typeof fetch>(async () => json(200, { items: [summary()] }));
  const runtime = createIdentityRuntime({ channel: () => undefined, fetchImpl });
  runtime.session.accept(authenticationResponse("signed-in"));
  appRuntimes.push(runtime);
  const view = render(
    <TestProviders>
      <IdentityProvider runtime={runtime}><AppLayout><StandardLayout>{children}</StandardLayout></AppLayout></IdentityProvider>
    </TestProviders>,
  );
  return { ...view, fetchImpl };
}

afterEach(() => { for (const runtime of appRuntimes.splice(0)) runtime.dispose(); });

beforeEach(() => {
  pathname = "/app/groups";
  searchParams = null;
  replace.mockReset();
});

describe("Application route shell", () => {
  it("provides semantic content, desktop navigation, active route and relative breadcrumbs", () => {
    renderApp();
    expect(screen.getAllByRole("main")).toHaveLength(1);
    expect(screen.getByRole("link", { name: "Skip to content" })).toHaveAttribute("href", "#app-main");
    expect(screen.getByRole("heading", { name: "Workspace content", level: 1 })).toBeInTheDocument();

    const navigation = screen.getByRole("navigation", { name: "Workspace navigation" });
    expect(within(navigation).getByRole("link", { name: "All groups" })).toHaveAttribute("aria-current", "page");
    expect(within(navigation).queryByRole("link", { name: "Dummy 2" })).not.toBeInTheDocument();
    expect(within(navigation).queryByRole("link", { name: "Dummy 3" })).not.toBeInTheDocument();

    const breadcrumbs = screen.getByRole("navigation", { name: "Breadcrumb" });
    const currentCrumb = within(breadcrumbs).getByText("Groups");
    expect(currentCrumb).toHaveAttribute("aria-current", "page");
    expect(currentCrumb).toHaveAttribute("data-size", "sm");
    expect(screen.getByRole("link", { name: "ShareWise workspace" })).toHaveAttribute("href", "/app/groups");
  });

  it("shares one directory between the sidebar and the searchable index", async () => {
    const { fetchImpl } = renderApp(<GroupsOverview />);
    const navigation = screen.getByRole("navigation", { name: "Workspace navigation" });
    const list = await screen.findByRole("list", { name: "Your groups" });
    expect(within(navigation).getByRole("link", { name: "Flat share" })).toHaveAttribute("href", `/app/groups/view?id=${GROUP_ID}&entry=1`);
    expect(within(list).getByRole("link", { name: "Flat share" })).toBeInTheDocument();
    await userEvent.setup().type(screen.getByRole("textbox", { name: "Search groups" }), "nonexistent");
    expect(screen.getByText("No groups match your search.")).toBeInTheDocument();
    expect(within(navigation).getByRole("link", { name: "Flat share" })).toBeInTheDocument();
    expect(fetchImpl).toHaveBeenCalledTimes(1);
  });

  it("drops an older directory response after authenticated lifetime replacement", async () => {
    const old = deferred<Response>();
    const fetchImpl = vi.fn<typeof fetch>().mockReturnValueOnce(old.promise).mockImplementation(async () => json(200, { items: [summary({ name: "New session group" })] }));
    const runtime = createIdentityRuntime({ channel: () => undefined, fetchImpl });
    runtime.session.accept(authenticationResponse("first"));
    appRuntimes.push(runtime);
    render(<TestProviders><IdentityProvider runtime={runtime}><AppLayout><StandardLayout><GroupsOverview /></StandardLayout></AppLayout></IdentityProvider></TestProviders>);
    await waitFor(() => expect(fetchImpl).toHaveBeenCalledTimes(1));
    await act(async () => runtime.session.accept(authenticationResponse("second", undefined, SESSION_TWO)));
    const list = await screen.findByRole("list", { name: "Your groups" });
    expect(within(list).getByRole("link", { name: "New session group" })).toBeInTheDocument();
    await act(async () => old.resolve(json(200, { items: [summary({ name: "Old session private group" })] })));
    expect(screen.queryByRole("link", { name: "Old session private group" })).not.toBeInTheDocument();
  });

  it("replaces the authenticated index with the Groups route", async () => {
    pathname = "/app";
    renderApp(<AppIndexRedirect />);
    await waitFor(() => expect(replace).toHaveBeenCalledWith("/app/groups"));
  });

  it("keeps deep routes navigable through collapsed breadcrumbs", async () => {
    pathname = financeRoutes.detail;
    const user = userEvent.setup();
    renderApp();

    const breadcrumbs = screen.getByRole("navigation", { name: "Breadcrumb" });
    expect(within(breadcrumbs).getByRole("link", { name: "Groups" })).toHaveAttribute("href", "/app/groups");
    expect(breadcrumbs.querySelector('[aria-current="page"]')).toHaveTextContent("Expense details");
    const disclosure = within(breadcrumbs).getByRole("button", { name: "Show 1 omitted breadcrumb locations" });
    await user.click(disclosure);
    expect(await screen.findByRole("menuitem", { name: "Group" })).toHaveAttribute("href", "/app/groups/view");
  });

  it("uses a Mantine hamburger to open and close the accessible mobile flyout", async () => {
    const user = userEvent.setup();
    renderApp();

    const toggle = screen.getByRole("button", { name: "Open navigation" });
    expect(toggle).toHaveClass("mantine-Burger-root");
    expect(within(screen.getByRole("banner")).queryByLabelText("ShareWise")).not.toBeInTheDocument();
    await user.click(toggle);
    const drawer = await screen.findByRole("dialog", { name: "Workspace navigation" });
    expect(drawer).toBeInTheDocument();
    expect(within(drawer).getByRole("link", { name: "All groups" })).toHaveAttribute("href", "/app/groups");
    expect(within(drawer).getByText("sharewise")).toBeInTheDocument();
    await user.click(within(drawer).getByRole("button", { name: "Close workspace navigation" }));
    expect(screen.getByRole("button", { name: "Open navigation" })).toHaveAttribute("aria-expanded", "false");

    await user.click(screen.getByRole("button", { name: "Open navigation" }));
    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Workspace navigation" })).not.toBeInTheDocument());
    expect(screen.getByRole("button", { name: "Open navigation" })).toHaveAttribute("aria-expanded", "false");
  });

  it("closes the compact rail after choosing a route, even when it remains hovered or focused", async () => {
    const user = userEvent.setup();
    renderApp();
    const navigation = screen.getByRole("navigation", { name: "Workspace navigation" });
    const rail = navigation.querySelector("[data-expanded]");
    expect(rail).not.toBeNull();
    const destination = within(navigation).getByRole("link", { name: "All groups" });
    // jsdom has no Next.js router: prevent document navigation while exercising onClick.
    destination.addEventListener("click", (event) => event.preventDefault());

    fireEvent.pointerEnter(rail!, { pointerType: "mouse" });
    expect(rail).toHaveAttribute("data-expanded", "true");
    await user.click(destination);
    expect(rail).toHaveAttribute("data-expanded", "false");

    // The pointer is still over the rail. Only leaving and reentering may expand it.
    fireEvent.pointerEnter(rail!, { pointerType: "mouse" });
    expect(rail).toHaveAttribute("data-expanded", "false");
    fireEvent.pointerLeave(rail!, { pointerType: "mouse" });
    fireEvent.pointerEnter(rail!, { pointerType: "mouse" });
    expect(rail).toHaveAttribute("data-expanded", "true");

    fireEvent.pointerLeave(rail!, { pointerType: "mouse" });
    fireEvent.focus(destination);
    expect(rail).toHaveAttribute("data-expanded", "true");
    fireEvent.blur(destination, { relatedTarget: document.body });
    expect(rail).toHaveAttribute("data-expanded", "false");

    fireEvent.focus(destination);
    fireEvent.click(destination);
    expect(rail).toHaveAttribute("data-expanded", "false");
  });

  it("opens account options and exposes the appearance submenu", async () => {
    const user = userEvent.setup();
    renderApp();

    const accountButton = screen.getByRole("button", { name: "Account menu" });
    expect(accountButton).toHaveClass("mantine-ActionIcon-root");
    expect(accountButton.style.getPropertyValue("--ai-bg")).toBe("transparent");
    expect(accountButton.style.getPropertyValue("--ai-hover")).toBe("var(--mantine-color-default-hover)");
    await user.click(accountButton);
    await user.click(await screen.findByRole("menuitem", { name: "Appearance" }));
    const back = screen.getByRole("menuitem", { name: "Back to account" });
    expect(back).not.toHaveFocus(); // Mouse navigation must not create sticky focused hover styling.
    await user.click(back);
    const appearance = await screen.findByRole("menuitem", { name: "Appearance" });
    expect(appearance).not.toHaveFocus();

    // Keyboard navigation still restores focus when switching menu views.
    appearance.focus();
    await user.keyboard("{Enter}");
    const keyboardBack = screen.getByRole("menuitem", { name: "Back to account" });
    expect(keyboardBack).toHaveFocus();
    await user.keyboard("{Enter}");
    expect(await screen.findByRole("menuitem", { name: "Appearance" })).toHaveFocus();

    await user.click(screen.getByRole("menuitem", { name: "Appearance" }));
    await user.click(await screen.findByRole("menuitem", { name: "Dark theme" }));
    expect(window.localStorage.getItem("mantine-color-scheme-value")).toBe("dark");
    await user.click(screen.getByRole("button", { name: "Account menu" }));
    expect(await screen.findByRole("menuitem", { name: "Appearance" })).toBeInTheDocument();
  });

  it("navigates to the account route from the menu without disturbing Appearance or mobile navigation", async () => {
    pathname = accountRoute.href;
    const user = userEvent.setup();
    renderApp();
    const breadcrumbs = screen.getByRole("navigation", { name: "Breadcrumb" });
    expect(within(breadcrumbs).getByRole("link", { name: "Groups" })).toHaveAttribute("href", "/app/groups");
    expect(within(breadcrumbs).getByText("Account")).toHaveAttribute("aria-current", "page");

    await user.click(screen.getByRole("button", { name: "Account menu" }));
    const accountItem = await screen.findByRole("menuitem", { name: "Account details" });
    expect(accountItem).toHaveAttribute("href", accountRoute.href);
    accountItem.addEventListener("click", (event) => event.preventDefault());
    await user.click(accountItem);
    await waitFor(() => expect(screen.queryByRole("menuitem", { name: "Account details" })).not.toBeInTheDocument());

    await user.click(screen.getByRole("button", { name: "Account menu" }));
    const appearance = await screen.findByRole("menuitem", { name: "Appearance" });
    appearance.focus();
    await user.keyboard("{Enter}");
    expect(screen.getByRole("menuitem", { name: "Back to account" })).toHaveFocus();
    await user.keyboard("{Enter}");
    expect(await screen.findByRole("menuitem", { name: "Appearance" })).toHaveFocus();

    await user.click(screen.getByRole("button", { name: "Open navigation" }));
    const drawer = await screen.findByRole("dialog", { name: "Workspace navigation" });
    expect(within(drawer).getByRole("link", { name: "All groups" })).toBeInTheDocument();
  });

  it("keeps the header noninteractive outside explicit controls", async () => {
    const user = userEvent.setup();
    const scrollTo = vi.fn();
    vi.stubGlobal("scrollTo", scrollTo);
    try {
      renderApp();
      const header = screen.getByRole("banner");
      expect(within(header).queryByRole("button", { name: "Scroll to top" })).not.toBeInTheDocument();
      await user.click(header);
      expect(scrollTo).not.toHaveBeenCalled();
      expect(within(header).getByRole("button", { name: "Open navigation" })).toHaveAttribute("aria-controls", "mobile-app-navigation");
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it("configures shared NavLink and Menu styling through Mantine's theme", async () => {
    const user = userEvent.setup();
    renderApp();
    const roles = cssVariablesResolver(DEFAULT_THEME);
    expect(roles.light["--sw-interactive-hover"]).not.toBe(roles.dark["--sw-interactive-hover"]);
    // Mantine's own NavLink inactive hover uses gray-0 and dark-6.
    expect(theme.colors?.gray?.[0]).toBe(roles.light["--sw-interactive-hover"]);
    expect(theme.colors?.dark?.[6]).toBe(roles.dark["--sw-interactive-hover"]);
    expect(roles.light["--mantine-color-default-hover"]).toBe("var(--sw-interactive-hover)");
    expect(roles.dark["--mantine-color-default-hover"]).toBe("var(--sw-interactive-hover)");
    expect(theme.components?.NavLink?.defaultProps).toMatchObject({ variant: "filled", autoContrast: true });
    expect(theme.components?.Menu?.styles).toMatchObject({
      dropdown: { background: "var(--sw-surface)", borderColor: "var(--sw-border)" },
      item: { "--menu-item-hover": "var(--mantine-color-default-hover)" },
    });
    expect(theme.components?.Burger?.defaultProps).toMatchObject({ color: "var(--mantine-color-text)" });
    expect(theme.components?.Burger?.styles).toMatchObject({
      root: { alignItems: "center", justifyContent: "center", minHeight: "2.75rem" },
    });
    const selected = within(screen.getByRole("navigation", { name: "Workspace navigation" }))
      .getByRole("link", { name: "All groups" });
    expect(selected.style.getPropertyValue("--nl-bg")).toBe("var(--mantine-color-indigoBrand-filled)");
    expect(selected.style.getPropertyValue("--nl-color")).toBe("var(--sw-action-ink)");
    await user.click(screen.getByRole("button", { name: "Account menu" }));
    expect(await screen.findByRole("menuitem", { name: "Appearance" })).toBeInTheDocument();
  });

  it("has no detectable structural accessibility violations", async () => {
    const { container } = renderApp();
    const results = await axe.run(container, { rules: { "color-contrast": { enabled: false } } });
    expect(results.violations).toEqual([]);
  });
});

describe("Application breadcrumbs", () => {
  it("reflects the application URL instead of the route-group directory", () => {
    expect(appBreadcrumbs("/app")).toEqual([{ href: "/app/groups", label: "Groups" }]);
    expect(appBreadcrumbs(financeRoutes.detail)).toEqual([
      { href: "/app/groups", label: "Groups" },
      { href: "/app/groups/view", label: "Group" },
      { href: financeRoutes.detail, label: "Expense details" },
    ]);
    expect(appBreadcrumbs("/app/groups/group-history")).toEqual([
      { href: "/app/groups", label: "Groups" },
      { href: "/app/groups/group-history", label: "Group History" },
    ]);
  });
});
