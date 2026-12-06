import "@testing-library/jest-dom/vitest";
import { cleanup, configure } from "@testing-library/react";
import { afterEach } from "vitest";

// UI tests use jsdom; API-client tests use the Node environment.
// The shared setup must not access browser globals in Node workers.
if (typeof window !== "undefined") {
  // Async DOM queries have their own deadline, independent of Vitest's whole-test budget.
  configure({ asyncUtilTimeout: 5_000 });

  // jsdom does not implement matchMedia; Mantine uses it for system color schemes.
  Object.defineProperty(window, "matchMedia", {
    writable: true,
    value: (query: string): MediaQueryList => ({
      matches: false,
      media: query,
      onchange: null,
      addListener: () => {},
      removeListener: () => {},
      addEventListener: () => {},
      removeEventListener: () => {},
      dispatchEvent: () => false,
    }),
  });

  // jsdom does not implement scrolling; Combobox uses this to keep keyboard selection visible.
  if (!("scrollIntoView" in HTMLElement.prototype)) {
    Object.defineProperty(HTMLElement.prototype, "scrollIntoView", { configurable: true, value: () => {} });
  }

  // jsdom has no CSS Font Loading API; Mantine's autosizing Textarea listens for font loads.
  if (!("fonts" in document)) {
    Object.defineProperty(document, "fonts", {
      configurable: true,
      value: new EventTarget(),
    });
  }

  afterEach(() => {
    cleanup();
    window.localStorage.clear();
  });
}
