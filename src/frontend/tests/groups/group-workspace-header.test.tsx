import { act, render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { GroupWorkspaceHeader } from "@/app/(app)/app/groups/_components/GroupWorkspaceHeader";
import { ShellAsideControlsContext } from "@/app/(app)/app/_components/shell-aside-context";
import { TestProviders } from "../support/TestProviders";

function tree(description: string | null) {
  return <TestProviders><ShellAsideControlsContext.Provider value={{
    expanded: false, modal: false, panelId: "group-info", registerTrigger: vi.fn(),
    toggle: vi.fn(), dismiss: vi.fn(), restoreFocus: vi.fn(),
  }}><GroupWorkspaceHeader name="Flat share" description={description} /></ShellAsideControlsContext.Provider></TestProviders>;
}

afterEach(() => vi.unstubAllGlobals());

describe("Group workspace description", () => {
  it("omits an absent description and does not offer expansion for a fitting description", () => {
    const view = render(tree(null));
    expect(screen.queryByRole("button", { name: "Show more" })).not.toBeInTheDocument();
    view.rerender(tree("Short description"));
    expect(screen.getByText("Short description")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Show more" })).not.toBeInTheDocument();
  });

  it("recalculates truncation on resize, expands, collapses and resets for replacement text", async () => {
    let notifyResize: ResizeObserverCallback | undefined;
    class Observer {
      constructor(callback: ResizeObserverCallback) { notifyResize = callback; }
      observe() {}
      disconnect() {}
    }
    vi.stubGlobal("ResizeObserver", Observer);
    const description = "A long description with enough content to wrap.";
    const view = render(tree(description));
    const text = screen.getByText(description);
    text.style.lineHeight = "20px";
    let naturalHeight = 100;
    Object.defineProperty(text, "scrollHeight", { get: () => naturalHeight });
    Object.defineProperty(text, "clientHeight", { get: () => Math.min(naturalHeight, screen.queryByRole("button", { name: "Show less" }) ? naturalHeight : 60) });
    const resize = () => act(() => notifyResize?.([], {} as ResizeObserver));
    resize();
    const user = userEvent.setup();
    const more = screen.getByRole("button", { name: "Show more" });
    expect(more).toHaveAttribute("aria-controls", text.id);
    expect(more).toHaveAttribute("aria-expanded", "false");
    await user.click(more);
    expect(screen.getByRole("button", { name: "Show less" })).toHaveAttribute("aria-expanded", "true");
    await user.click(screen.getByRole("button", { name: "Show less" }));
    expect(screen.getByRole("button", { name: "Show more" })).toHaveAttribute("aria-expanded", "false");
    await user.click(screen.getByRole("button", { name: "Show more" }));
    expect(screen.getByRole("button", { name: "Show less" })).toHaveFocus();
    naturalHeight = 40;
    resize();
    expect(screen.queryByRole("button", { name: /Show (more|less)/ })).not.toBeInTheDocument();
    expect(text).toHaveFocus();
    expect(text).toHaveAttribute("tabindex", "-1");
    naturalHeight = 100;
    resize();
    expect(screen.getByRole("button", { name: "Show more" })).toHaveAttribute("aria-expanded", "false");
    const information = screen.getByRole("button", { name: "Group information" });
    information.focus();
    naturalHeight = 40;
    resize();
    expect(screen.queryByRole("button", { name: "Show more" })).not.toBeInTheDocument();
    expect(information).toHaveFocus();
    naturalHeight = 100;
    resize();
    await user.click(screen.getByRole("button", { name: "Show more" }));
    view.rerender(tree("Replacement description"));
    expect(screen.queryByRole("button", { name: "Show less" })).not.toBeInTheDocument();
  });
});
