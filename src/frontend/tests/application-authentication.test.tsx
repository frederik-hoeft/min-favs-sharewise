import { act, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { useState, type ReactNode } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { IdentityProvider, useAuthenticatedApis } from "@/app/identity-provider";
import AppLayout from "@/app/(app)/app/layout";
import StandardLayout from "@/app/(app)/app/(standard)/layout";
import { createIdentityRuntime } from "@/core/identity";
import { TestProviders } from "./support/TestProviders";
import { ControlledLocks, SESSION_TWO, authenticationResponse, deferred, jsonResponse, problemResponse } from "./identity/support";

const { replace } = vi.hoisted(() => ({ replace: vi.fn() }));
let pathname = "/app/account";
vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace }),
  usePathname: () => pathname,
}));

function withDirectory(fetchImpl: typeof fetch): typeof fetch {
  return (input, init) => String(input).endsWith("/api/groups/v1/groups") ? Promise.resolve(jsonResponse({ items: [] })) : fetchImpl(input, init);
}

const runtimes: Array<ReturnType<typeof createIdentityRuntime>> = [];
function mount(runtime: ReturnType<typeof createIdentityRuntime>, children: ReactNode = <div>Protected workspace content</div>) {
  runtimes.push(runtime);
  return render(
    <TestProviders><IdentityProvider runtime={runtime}>
      <AppLayout><StandardLayout>{children}</StandardLayout></AppLayout>
    </IdentityProvider></TestProviders>,
  );
}

afterEach(() => {
  for (const runtime of runtimes.splice(0)) runtime.dispose();
  replace.mockReset();
  pathname = "/app/account";
  window.history.replaceState({}, "", "/");
});

describe("authenticated workspace layout", () => {
  it.each(["/app", "/app/groups", "/app/groups/view/expenses/detail", "/app/account"])(
    "redirects unauthenticated visitors to sign-in before rendering the %s workspace shell", async (route) => {
      pathname = route;
      window.history.replaceState({}, "", route);
      const runtime = createIdentityRuntime({ fetchImpl: withDirectory(vi.fn()), locks: () => undefined });
      runtime.session.invalidate("unauthorized");
      mount(runtime);
      expect(screen.queryByText("Protected workspace content")).not.toBeInTheDocument();
      expect(screen.queryByRole("navigation", { name: "Workspace navigation" })).not.toBeInTheDocument();
      await waitFor(() => expect(replace).toHaveBeenCalledWith(
        `/auth/login?next=${encodeURIComponent(route)}`,
      ));
    },
  );

  it("restores an existing cookie session before showing a nested workspace route", async () => {
    pathname = "/app/groups/new";
    const fetchImpl = vi.fn(async (path: RequestInfo | URL) =>
      String(path).endsWith("/csrf") ? jsonResponse({ token: "csrf" }) : jsonResponse(authenticationResponse("restored")),
    );
    const runtime = createIdentityRuntime({ fetchImpl: withDirectory(fetchImpl as typeof fetch),
      locks: () => new ControlledLocks().manager });
    mount(runtime);
    expect(screen.queryByText("Protected workspace content")).not.toBeInTheDocument();
    await screen.findByText("Protected workspace content");
    expect(runtime.session.getAccessToken()).toBe("restored");
    expect(replace).not.toHaveBeenCalled();
    expect(fetchImpl).toHaveBeenCalledTimes(2);
  });

  it("renders private content only for an authenticated session", async () => {
    const runtime = createIdentityRuntime({ fetchImpl: withDirectory(vi.fn()) });
    runtime.session.accept(authenticationResponse("current"));
    mount(runtime);
    expect(screen.getByText("Protected workspace content")).toBeInTheDocument();
    expect(screen.getByRole("navigation", { name: "Workspace navigation" })).toBeInTheDocument();
    expect(replace).not.toHaveBeenCalled();
    await act(async () => runtime.session.invalidate("unauthorized"));
    expect(screen.queryByText("Protected workspace content")).not.toBeInTheDocument();
    expect(screen.queryByRole("navigation", { name: "Workspace navigation" })).not.toBeInTheDocument();
    await waitFor(() => expect(replace).toHaveBeenCalledWith("/auth/login?next=%2Fapp%2Faccount"));
  });

  it("owns the lifetime of ordinary workspace components without involving their local state in authentication", async () => {
    function Draft() {
      const [draft, setDraft] = useState("");
      return <input aria-label="Workspace draft" value={draft} onChange={(event) => setDraft(event.target.value)} />;
    }
    const runtime = createIdentityRuntime({ fetchImpl: withDirectory(vi.fn()) });
    runtime.session.accept(authenticationResponse("first"));
    mount(runtime, <Draft />);
    const draft = screen.getByRole("textbox", { name: "Workspace draft" });
    fireEvent.change(draft, { target: { value: "Private unsaved draft" } });
    await act(async () => runtime.session.accept(authenticationResponse("renewed")));
    expect(screen.getByRole("textbox", { name: "Workspace draft" })).toBe(draft);
    expect(draft).toHaveValue("Private unsaved draft");
    await act(async () => runtime.session.accept(authenticationResponse("replacement", undefined, SESSION_TWO)));
    expect(draft).not.toBeInTheDocument();
    expect(screen.getByRole("textbox", { name: "Workspace draft" })).toHaveValue("");
  });

  it.each([false, true])("rejects a suspended old workspace workflow before dispatch (prior request: %s)", async (priorRequest) => {
    const pause = deferred<void>();
    const reachedPause = deferred<void>();
    const completed = deferred<unknown>();
    const fetchImpl = vi.fn(async () => jsonResponse({ ok: true }));
    function Workflow() {
      const { api } = useAuthenticatedApis();
      async function execute() {
        try {
          if (priorRequest) await api.get("/finance/v1/draft");
          reachedPause.resolve();
          await pause.promise;
          await api.post("/finance/v1/expenses", { draft: "old account data" });
          completed.resolve("unexpected success");
        } catch (error) {
          completed.resolve(error);
        }
      }
      return <button onClick={() => void execute()}>Start workflow</button>;
    }
    const runtime = createIdentityRuntime({ fetchImpl: withDirectory(fetchImpl as typeof fetch) });
    runtime.session.accept(authenticationResponse("first"));
    mount(runtime, <Workflow />);
    fireEvent.click(screen.getByRole("button", { name: "Start workflow" }));
    await reachedPause.promise;
    await act(async () => runtime.session.accept(authenticationResponse("replacement", undefined, SESSION_TWO)));
    pause.resolve();
    expect(await completed.promise).toMatchObject({ code: "session_context_changed" });
    expect(fetchImpl).toHaveBeenCalledTimes(priorRequest ? 1 : 0);
  });

  it("keeps a retained workspace API stable across bearer rotation and uses the renewed bearer", async () => {
    const pause = deferred<void>();
    const completed = deferred<unknown>();
    const fetchImpl = vi.fn<typeof fetch>(async () => jsonResponse({ ok: true }));
    const observed: Array<ReturnType<typeof useAuthenticatedApis>> = [];
    function Workflow() {
      const apis = useAuthenticatedApis();
      observed.push(apis);
      async function execute() {
        await pause.promise;
        try { completed.resolve(await apis.api.post("/finance/v1/expenses", {})); }
        catch (error) { completed.resolve(error); }
      }
      return <button onClick={() => void execute()}>Start workflow</button>;
    }
    const runtime = createIdentityRuntime({ fetchImpl: withDirectory(fetchImpl as typeof fetch) });
    runtime.session.accept(authenticationResponse("first"));
    mount(runtime, <Workflow />);
    fireEvent.click(screen.getByRole("button", { name: "Start workflow" }));
    await act(async () => runtime.session.accept(authenticationResponse("renewed")));
    pause.resolve();
    expect(await completed.promise).toEqual({ ok: true });
    expect(fetchImpl).toHaveBeenCalledTimes(1);
    expect((fetchImpl.mock.calls[0][1]?.headers as Headers).get("Authorization")).toBe("Bearer renewed");
    expect(observed.every((apis) => apis === observed[0])).toBe(true);
  });

  it("preserves an app-local return path, including query, for terminal reauthentication", async () => {
    pathname = "/app/groups/view/expenses/detail";
    window.history.replaceState({}, "", `${pathname}?tab=expenses`);
    const runtime = createIdentityRuntime({ fetchImpl: withDirectory(vi.fn()) });
    runtime.session.invalidate("expired");
    mount(runtime);
    await waitFor(() => expect(replace).toHaveBeenCalledWith(
      "/auth/login?next=%2Fapp%2Fgroups%2Fview%2Fexpenses%2Fdetail%3Ftab%3Dexpenses",
    ));
  });

  it("does not redirect when restoration fails before refresh submission; retry stays available", async () => {
    const fetchImpl = vi.fn();
    const runtime = createIdentityRuntime({ fetchImpl: withDirectory(fetchImpl as typeof fetch), locks: () => undefined });
    mount(runtime);
    expect(screen.queryByText("Protected workspace content")).not.toBeInTheDocument();
    await screen.findByRole("button", { name: "Retry session check" });
    expect(replace).not.toHaveBeenCalled();
    expect(fetchImpl).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "Retry session check" }));
    expect(replace).not.toHaveBeenCalled();
  });

  it("suspends the old account on a cross-tab context switch, without navigating under another identity", async () => {
    const runtime = createIdentityRuntime({ fetchImpl: withDirectory(vi.fn()) });
    runtime.session.accept(authenticationResponse("current"));
    mount(runtime);
    await act(async () => runtime.session.markContextChanged());
    expect(screen.getByText(/Another sign-in changed the browser session/)).toBeInTheDocument();
    expect(screen.queryByText("Protected workspace content")).not.toBeInTheDocument();
    expect(replace).not.toHaveBeenCalled();
  });

  it("reloads the complete bounded financial deep link without retaining the old workspace", async () => {
    pathname = "/app/groups/view/expenses/detail";
    const route = `${pathname}?id=30000000-0000-4000-8000-000000000001&expenseKey=40000000-0000-4000-8000-000000000001&maxRevision=0000000000000001#revision-1`;
    window.history.replaceState({}, "", route);
    function Draft() {
      const [draft, setDraft] = useState("");
      return <input aria-label="Workspace draft" value={draft} onChange={(event) => setDraft(event.target.value)} />;
    }
    const runtime = createIdentityRuntime({ fetchImpl: withDirectory(vi.fn()) });
    runtime.session.accept(authenticationResponse("current"));
    mount(runtime, <Draft />);
    const old = screen.getByRole("textbox", { name: "Workspace draft" });
    fireEvent.change(old, { target: { value: "Private unsaved draft" } });
    await act(async () => runtime.session.markContextChanged());
    expect(old).not.toBeInTheDocument();
    const reload = screen.getByRole("button", { name: "Reload page" });
    // jsdom reports the native reload attempt but cannot perform document navigation.
    fireEvent.click(reload);
    expect(window.location.pathname + window.location.search + window.location.hash).toBe(route);
    expect(replace).not.toHaveBeenCalled();
    expect(screen.queryByRole("textbox", { name: "Workspace draft" })).not.toBeInTheDocument();
    await act(async () => runtime.session.accept(authenticationResponse("replacement", undefined, SESSION_TWO)));
    expect(screen.getByRole("textbox", { name: "Workspace draft" })).toHaveValue("");
  });

  it("redirects after shared HTTP recovery confirms an expired bearer cannot refresh", async () => {
    const fetchImpl = vi.fn(async (path: RequestInfo | URL) => {
      if (String(path).endsWith("/csrf")) return jsonResponse({ token: "csrf" });
      return problemResponse(401, String(path).endsWith("/refresh") ? "refresh_token_invalid" : "invalid_credential");
    });
    const runtime = createIdentityRuntime({ fetchImpl: withDirectory(fetchImpl as typeof fetch),
      locks: () => new ControlledLocks().manager });
    runtime.session.accept(authenticationResponse("expired"));
    mount(runtime);
    // The client performs bounded recovery; the guard observes its terminal state.
    await expect(runtime.api.get("/iam/v1/account")).rejects.toMatchObject({ status: 401 });
    await waitFor(() => expect(replace).toHaveBeenCalledWith("/auth/login?next=%2Fapp%2Faccount"));
    expect(runtime.session.getAccessToken()).toBeUndefined();
    expect(fetchImpl).toHaveBeenCalledTimes(3);
  });

  it("does not redirect after an application-level 401 that does not invalidate the session", async () => {
    const fetchImpl = vi.fn(async () => problemResponse(401, "unauthenticated"));
    const runtime = createIdentityRuntime({ fetchImpl: withDirectory(fetchImpl as typeof fetch) });
    runtime.session.accept(authenticationResponse("current"));
    mount(runtime);
    await expect(runtime.api.get("/iam/v1/account")).rejects.toMatchObject({ status: 401, code: "unauthenticated" });
    expect(runtime.session.getSnapshot().status).toBe("authenticated");
    expect(screen.getByText("Protected workspace content")).toBeInTheDocument();
    expect(replace).not.toHaveBeenCalled();
  });
});
