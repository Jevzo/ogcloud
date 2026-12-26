import { useSyncExternalStore } from "react";

/** The app's own pages; src-tauri/src/windows.rs names them behind the `#` too. */
const PAGES = ["networks", "settings"] as const;

type OwnPage = (typeof PAGES)[number];

export function showPage(page: OwnPage): void {
  window.location.hash = page;
}

export function useOwnPage(): OwnPage {
  const named = useSyncExternalStore(onHashChange, () => window.location.hash);
  return PAGES.find((page) => named === `#${page}`) ?? "networks";
}

function onHashChange(changed: () => void): () => void {
  window.addEventListener("hashchange", changed);
  return () => window.removeEventListener("hashchange", changed);
}
