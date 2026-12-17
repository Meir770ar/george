import { WINDOWS } from "./system";

const KEYS: Record<string, string> = WINDOWS
  ? { ctrl: "Ctrl", alt: "Alt", shift: "Shift", super: "Win", cmd: "Win" }
  : { ctrl: "⌃", alt: "⌥", shift: "⇧", super: "⌘", cmd: "⌘" };
/** A shortcut as the keys on the keyboard show it. */
export const keysOf = (combo: string) =>
  combo
    .split("+")
    .filter(Boolean)
    .map((k) => KEYS[k] ?? k.replace(/^Key|^Digit/, ""));
