import { useSyncExternalStore } from "react";
import type { Telegram } from "telegram-web-app";

type Feedback = "tap" | "select" | "success" | "warning" | "error";

// Missing when telegram.org could not be reached.
const app = (window as { Telegram?: Telegram }).Telegram?.WebApp;

/** The part of Telegram's Mini App interface this page uses. */
export const telegram = {
  loaded: app !== undefined,
  /** Signed proof of who opened the page; empty outside Telegram. */
  initData: app?.initData ?? "",
  platform: app?.platform ?? "unknown",

  start() {
    app?.expand();
    // Older versions of Telegram throw, and stay with what `expand` does.
    if (app?.isVersionAtLeast("8.0")) app.requestFullscreen();
    app?.setHeaderColor("bg_color");
    app?.setBackgroundColor("bg_color");
    app?.setBottomBarColor("bg_color");
    app?.ready();
  },

  close: () => app?.close(),

  feedback(kind: Feedback) {
    const haptics = app?.HapticFeedback;
    if (kind === "tap") haptics?.impactOccurred("light");
    else if (kind === "select") haptics?.selectionChanged();
    else haptics?.notificationOccurred(kind);
  },

  /** Shows the back button until the returned function is called. */
  onBack(handler: () => void) {
    app?.BackButton.onClick(handler);
    app?.BackButton.show();
    return () => {
      app?.BackButton.offClick(handler);
      app?.BackButton.hide();
    };
  },

  /** Makes it hard to close the page by accident. */
  keepOpen() {
    app?.enableClosingConfirmation();
    app?.disableVerticalSwipes();
    return () => {
      app?.disableClosingConfirmation();
      app?.enableVerticalSwipes();
    };
  },
};

const systemDark = window.matchMedia("(prefers-color-scheme: dark)");

const colorScheme = () =>
  telegram.initData
    ? (app?.colorScheme ?? "light")
    : systemDark.matches
      ? "dark"
      : "light";

const onThemeChange = (listener: () => void) => {
  app?.onEvent("themeChanged", listener);
  systemDark.addEventListener("change", listener);
  return () => {
    app?.offEvent("themeChanged", listener);
    systemDark.removeEventListener("change", listener);
  };
};

/**
 * Colours need no code: Telegram keeps its `--tg-theme-*` variables up to date
 * and `app.css` maps them. Only the `dark` class has to follow.
 */
export const followTheme = () => {
  const apply = () =>
    document.documentElement.classList.toggle("dark", colorScheme() === "dark");
  apply();
  onThemeChange(apply);
};

export const useColorScheme = () =>
  useSyncExternalStore(onThemeChange, colorScheme);
