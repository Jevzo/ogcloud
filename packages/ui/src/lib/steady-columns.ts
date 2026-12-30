import {
  type RefObject,
  useEffect,
  useEffectEvent,
  useLayoutEffect,
  useRef,
} from "react";

/**
 * Holds the columns of a virtualised table still. Only the rows in view exist, so a table sized by its rows would move
 * its columns every few rows: they keep the widths they have until the box gets another width or a cell does not fit.
 */
export function useSteadyColumns(
  scroller: RefObject<HTMLElement | null>,
  steady: boolean,
): void {
  const heldAt = useRef<string>(undefined);
  const settle = () => {
    const table = scroller.current?.querySelector("table");
    if (!steady || table == null) return;
    const heads = headsOf(table);
    const at = `${scroller.current?.clientWidth} ${heads.length}`;
    if (heldAt.current === at && fits(table)) return;
    letGo(table);
    const widths = heads.map((head) => head.getBoundingClientRect().width);
    for (const [index, head] of heads.entries())
      head.style.width = `${widths[index]}px`;
    table.style.tableLayout = "fixed";
    heldAt.current = at;
  };
  // Before each paint, since every render may bring other rows.
  useLayoutEffect(settle);

  const onResize = useEffectEvent(settle);
  useEffect(() => {
    const box = scroller.current;
    const table = box?.querySelector("table");
    if (!steady || box === null || table == null) return;
    const observer = new ResizeObserver(() => onResize());
    observer.observe(box);
    return () => {
      observer.disconnect();
      letGo(table);
      heldAt.current = undefined;
    };
  }, [scroller, steady]);
}

function headsOf(table: HTMLTableElement): HTMLElement[] {
  return [...table.querySelectorAll<HTMLElement>("thead th")];
}

function fits(table: HTMLTableElement): boolean {
  return [...table.querySelectorAll("tbody td")].every(
    (cell) => cell.scrollWidth <= cell.clientWidth,
  );
}

function letGo(table: HTMLTableElement): void {
  table.style.tableLayout = "";
  for (const head of headsOf(table)) head.style.width = "";
}
