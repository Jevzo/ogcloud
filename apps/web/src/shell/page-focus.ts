import { documentTitle } from "@ogcloud/ui";
import { type RefObject, useLayoutEffect, useRef } from "react";

const PAGE_ID = "page";

/** Puts the keyboard and screen readers at the start of the page, past the navigation. */
export function focusPage(): void {
  document.getElementById(PAGE_ID)?.focus({ preventScroll: true });
}

/**
 * The `<main>` of the page at [pathname]: when that changes it takes the focus, which would otherwise be lost with the
 * old page, and the tab says [name] until the page's own header does.
 */
export function usePage(
  pathname: string,
  name: string | undefined,
): { id: string; ref: RefObject<HTMLElement | null>; tabIndex: number } {
  const main = useRef<HTMLElement>(null);
  const shown = useRef(pathname);
  useLayoutEffect(() => {
    if (shown.current === pathname) return;
    shown.current = pathname;
    if (name !== undefined) document.title = documentTitle(name);
    main.current?.focus({ preventScroll: true });
  }, [pathname, name]);
  return { id: PAGE_ID, ref: main, tabIndex: -1 };
}
