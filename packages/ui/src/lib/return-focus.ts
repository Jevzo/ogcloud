import { useRef } from "react";

/** Gives the focus to the page itself, where whatever had it is gone, instead of nowhere. */
export function focusPage(): void {
  document.querySelector("main")?.focus({ preventScroll: true });
}

/** What opened each layer that has closed, since a dialog's opener may stand in a drawer that is gone by then. */
const openedFrom = new WeakMap<Element, HTMLElement>();

/**
 * What to come back to: the focused element, or for a menu's item the menu's button, since the menu closes. Nothing
 * where nothing had the focus, as after a click in Safari, which gives it to no button or link.
 */
function focused(): HTMLElement | null {
  const element = document.activeElement;
  const menu = element?.closest("[role=menu]");
  const opener =
    menu == null
      ? element
      : document.getElementById(menu.getAttribute("aria-labelledby") ?? "");
  return opener instanceof HTMLElement && opener !== document.body
    ? opener
    : null;
}

/**
 * Gives the focus back to what opened a layer, as its `onCloseAutoFocus`, or to the page if `goesOn`. Radix does so
 * only for triggers of its own, and dialogs, drawers and ⌘K open from any button, row or key.
 */
export function useReturnFocus(
  open: boolean,
): (event: Event, goesOn?: boolean) => void {
  const wasOpen = useRef(false);
  const opener = useRef<HTMLElement | null>(null);
  // The layer the opener stands in, asked now because a removed button no longer knows it.
  const around = useRef<Element | null>(null);
  // While rendering, since the layer takes the focus as soon as it is on the page.
  if (open && !wasOpen.current) {
    opener.current = focused();
    around.current = opener.current?.closest("[role=dialog]") ?? null;
  }
  wasOpen.current = open;
  return (event, goesOn = false) => {
    event.preventDefault();
    const back =
      opener.current?.isConnected === false && around.current !== null
        ? openedFrom.get(around.current)
        : opener.current;
    // Kept for a layer opened from this one, also where the focus goes on: leaving may still be asked about.
    if (back != null && event.currentTarget instanceof Element)
      openedFrom.set(event.currentTarget, back);
    // A dialog that deleted something may have taken along the button that opened it.
    if (back?.isConnected === true && !goesOn) back.focus();
    else focusPage();
  };
}
