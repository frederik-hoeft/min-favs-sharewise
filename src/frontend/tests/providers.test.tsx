import { ActionIcon, Alert, Button, DEFAULT_THEME, luminance, PasswordInput, TextInput, useMantineColorScheme } from "@mantine/core";
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { Providers } from "@/app/providers";
import { cssVariablesResolver, theme } from "@/lib/theme";

function ThemeAwareButton({ onClick }: { onClick: () => void }) {
  const { colorScheme } = useMantineColorScheme();

  return (
    <Button onClick={onClick}>
      Active color scheme: {colorScheme}
    </Button>
  );
}

describe("Mantine application provider", () => {
  it("applies shared input radius and semantic feedback styling across the application", () => {
    const { container } = render(
      <Providers>
        <TextInput label="Email" type="email" />
        <PasswordInput label="Password" />
        <Alert color="red" title="Problem">Please retry.</Alert>
        <Alert color="gray" title="Notice">Informational feedback.</Alert>
        <Alert title="Information">Ordinary feedback.</Alert>
        <Alert color="yellow" title="Warning">Review before continuing.</Alert>
      </Providers>,
    );
    const email = screen.getByRole("textbox", { name: "Email" });
    const password = screen.getByLabelText("Password");
    // Mantine provides the same radius through Input defaults rather than
    // independently configured props on each page or input type.
    expect(email.closest(".mantine-Input-wrapper")).toHaveStyle("--input-radius: 0.5625rem");
    expect(password.closest(".mantine-Input-wrapper")).toHaveStyle("--input-radius: 0.5625rem");
    const alerts = container.querySelectorAll(".mantine-Alert-root");
    expect(alerts[0]?.getAttribute("style")).toContain("background-color: var(--sw-danger-surface)");
    for (const alert of [alerts[1], alerts[2]]) {
      expect(alert?.getAttribute("style")).toContain("background-color: var(--sw-notice-surface)");
      expect(alert?.getAttribute("style")).toContain("1px solid var(--sw-notice-border)");
    }
    expect(alerts[3]?.getAttribute("style")).toContain("background-color: var(--sw-warning-surface)");
  });

  it("shares neutral secondary and tertiary interactions across text and icon controls", () => {
    render(<Providers>
      <Button variant="default">Secondary</Button>
      <Button variant="subtle" color="gray">Tertiary</Button>
      <ActionIcon variant="subtle" aria-label="Edit details">E</ActionIcon>
      <Button>Primary</Button>
    </Providers>);
    const secondary = screen.getByRole("button", { name: "Secondary" });
    expect(secondary.style.getPropertyValue("--button-bg")).toBe("var(--mantine-color-default)");
    expect(secondary.style.getPropertyValue("--button-hover")).toBe("var(--sw-secondary-hover)");
    expect(secondary.style.getPropertyValue("--button-bd")).toContain("var(--mantine-color-default-border)");
    expect(screen.getByRole("button", { name: "Tertiary" }).style.getPropertyValue("--button-hover")).toBe("var(--mantine-color-default-hover)");
    expect(screen.getByRole("button", { name: "Edit details" }).style.getPropertyValue("--ai-hover")).toBe("var(--mantine-color-default-hover)");
    expect(screen.getByRole("button", { name: "Primary" }).style.getPropertyValue("--button-hover")).toBe("var(--sw-primary-hover)");
  });

  it("keeps theme foregrounds legible on shared interaction and feedback surfaces", () => {
    const roles = cssVariablesResolver(DEFAULT_THEME);
    const contrast = (foreground: string, background: string) => {
      const a = luminance(foreground), b = luminance(background);
      return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    };
    for (const scheme of ["light", "dark"] as const) {
      const colors = roles[scheme];
      const palette = theme.colors?.indigoBrand;
      if (!palette) throw new Error("Missing primary palette");
      const accent = palette[scheme === "light" ? 6 : 4];
      for (const background of ["--sw-secondary-surface", "--sw-secondary-hover", "--sw-interactive-hover", "--sw-notice-surface", "--sw-warning-surface", "--sw-danger-surface"] as const) {
        expect(contrast(colors["--sw-ink"], colors[background])).toBeGreaterThanOrEqual(4.5);
      }
      for (const [ink, surface] of [["--sw-muted", "--sw-notice-surface"], ["--sw-warning-ink", "--sw-warning-surface"], ["--sw-danger-ink", "--sw-danger-surface"], ["--sw-action-ink", "--sw-primary-hover"]] as const) {
        expect(contrast(colors[ink], colors[surface])).toBeGreaterThanOrEqual(4.5);
      }
      expect(contrast(colors["--sw-action-ink"], accent)).toBeGreaterThanOrEqual(4.5);
      expect(contrast(accent, colors["--sw-notice-surface"])).toBeGreaterThanOrEqual(4.5);
    }
  });

  it("supplies a color scheme and renders accessible interactive controls", async () => {
    const onClick = vi.fn();
    const user = userEvent.setup();
    render(
      <Providers>
        <ThemeAwareButton onClick={onClick} />
      </Providers>,
    );

    await user.click(screen.getByRole("button", { name: /active color scheme:/i }));
    expect(onClick).toHaveBeenCalledOnce();
  });
});
