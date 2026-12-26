import { createContext, useContext } from "react";
import { readStored, writeStored } from "./stored.ts";

const THEMES = ["system", "light", "dark"] as const;

/** The theme follows the system unless the user picked one, which is remembered on this device. */
export type ThemeChoice = (typeof THEMES)[number];

export interface Preferences {
  theme: ThemeChoice;
}

const KEY = "ogcloud.preferences";
const DEFAULTS: Preferences = { theme: "system" };

export function readPreferences(storage: Storage = localStorage): Preferences {
  const stored = readStored(KEY, storage);
  if (typeof stored !== "object" || stored === null) return DEFAULTS;
  // Only the known fields, so settings that are gone (density, D-0235; a small sidebar, D-0313) drop out on the next write.
  const theme = THEMES.find(
    (choice) => choice === (stored as Record<string, unknown>).theme,
  );
  return theme === undefined ? DEFAULTS : { theme };
}

export function writePreferences(
  preferences: Preferences,
  storage: Storage = localStorage,
): void {
  writeStored(KEY, preferences, storage);
}

/** The display preferences and how to change them, shared by the shell and the account page. */
export const PreferencesContext = createContext<{
  preferences: Preferences;
  change: (next: Preferences) => void;
}>({ preferences: DEFAULTS, change: () => undefined });

export function usePreferences() {
  return useContext(PreferencesContext);
}

/** The tokens' stylesheet switches on this attribute. */
export function applyPreferences(
  { theme }: Preferences,
  root: HTMLElement = document.documentElement,
): void {
  if (theme === "system") delete root.dataset.theme;
  else root.dataset.theme = theme;
}
