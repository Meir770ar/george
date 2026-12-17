import { useSyncExternalStore } from "react";
import { HE } from "./he";

/** The languages George's own words come in. English is the source and needs no table. */
export type UiLanguage = "en" | "he";

const SETTINGS_KEY = "george.settings";
const RTL: ReadonlySet<UiLanguage> = new Set(["he"]);
const TABLES: Record<UiLanguage, Record<string, string>> = { en: {}, he: HE };

/** What the system says, for "auto": the Mac's or Windows' language, as the webview sees it. */
function systemLanguage(): UiLanguage {
  const wanted = typeof navigator === "undefined" ? [] : navigator.languages ?? [navigator.language];
  return wanted.some((l) => l?.toLowerCase().startsWith("he") || l?.toLowerCase().startsWith("iw")) ? "he" : "en";
}

/** "auto", "en" or "he", as kept in Settings, to the language shown. */
export function resolveLanguage(setting: string | undefined): UiLanguage {
  if (setting === "en" || setting === "he") return setting;
  return systemLanguage();
}

function saved(): string | undefined {
  try {
    return (JSON.parse(localStorage.getItem(SETTINGS_KEY) ?? "{}") as { uiLanguage?: string }).uiLanguage;
  } catch {
    return undefined;
  }
}

let current: UiLanguage = resolveLanguage(saved());
const listeners = new Set<() => void>();

function apply() {
  if (typeof document === "undefined") return;
  document.documentElement.lang = current;
  document.documentElement.dir = RTL.has(current) ? "rtl" : "ltr";
}
apply();

/** Show George in this language from now on, in this window. */
export function setLanguage(setting: string | undefined) {
  const next = resolveLanguage(setting);
  if (next === current) return;
  current = next;
  apply();
  listeners.forEach((l) => l());
}

// The bar, the mark and the pages are windows of their own: when Settings changes the
// language in the app, they hear of it through storage.
if (typeof window !== "undefined") {
  window.addEventListener("storage", (e) => {
    if (e.key === SETTINGS_KEY) setLanguage(saved());
  });
}

export const language = () => current;
export const isRtl = () => RTL.has(current);

/**
 * George's words in the language shown. The English text is the key, so a string with no
 * translation yet shows in English. `{name}` in the text is filled from `vars`.
 */
export function t(english: string, vars?: Record<string, string | number>): string {
  const text = TABLES[current][english] ?? english;
  return vars ? text.replace(/\{(\w+)\}/g, (whole, key: string) => (key in vars ? String(vars[key]) : whole)) : text;
}

/** Re-render a component when the language changes. Call it at the top of each root. */
export function useLanguage(): UiLanguage {
  return useSyncExternalStore(
    (l) => {
      listeners.add(l);
      return () => listeners.delete(l);
    },
    () => current,
  );
}
