import { useNavigate, useSearch } from "@tanstack/react-router";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { TYPING_PAUSE_MS, useDebounced } from "./debounce.ts";

type Filters = Record<string, string>;

/** What a list can be narrowed by: every filter at rest, and which values those with a fixed set take. */
export interface ListFilters<T extends Filters> {
  rest: T;
  takes?: { [K in keyof T]?: (value: string) => boolean };
}

/** The filters an address holds, for a route's `validateSearch`; a value a filter does not take is left out. */
export function filtersIn<T extends Filters>(
  { rest, takes }: ListFilters<T>,
  search: Record<string, unknown>,
): Partial<T> {
  const held = Object.keys(rest).flatMap((key) => {
    const value = search[key];
    // The router reads an address's digits as a number.
    const text = typeof value === "number" ? String(value) : value;
    return typeof text === "string" && (takes?.[key]?.(text) ?? true)
      ? [[key, text]]
      : [];
  });
  return Object.fromEntries(held) as Partial<T>;
}

/** The tab an address names, for a route's `validateSearch`; none stands for the page's first. */
export function sectionIn<S extends string>(
  sections: readonly S[],
  search: Record<string, unknown>,
): { section?: S } {
  const section = sections.find((name) => name === search.section);
  return section === undefined ? {} : { section };
}

/** The filters that narrow the list, trimmed; one still being typed that it does not take yet is left out. */
function narrowing<T extends Filters>(
  { rest, takes }: ListFilters<T>,
  filters: T,
): Partial<T> {
  return Object.fromEntries(
    Object.keys(rest).flatMap((key) => {
      const value = filters[key]?.trim();
      return value === undefined ||
        value === rest[key] ||
        takes?.[key]?.(value) === false
        ? []
        : [[key, value]];
    }),
  ) as Partial<T>;
}

/**
 * A list's filters, which its address holds too, so a reload, the way back and a shared link keep them. The controls
 * answer at once; the address follows when typing pauses, and leads when a link or the back button changes it.
 */
export function useListFilters<T extends Filters>(list: ListFilters<T>) {
  const { rest } = list;
  const navigate = useNavigate();
  const search = useSearch({ strict: false });
  const address = JSON.stringify(filtersIn(list, search));
  const [filters, setFilters] = useState<T>(() => ({
    ...rest,
    ...JSON.parse(address),
  }));
  const paused = useDebounced(filters, TYPING_PAUSE_MS);
  const settled = useMemo(() => narrowing(list, paused), [list, paused]);
  const written = useRef(address);

  useEffect(() => {
    if (address === written.current) return;
    written.current = address;
    setFilters({ ...rest, ...JSON.parse(address) });
  }, [address, rest]);
  useEffect(() => {
    const next = JSON.stringify(settled);
    if (next === written.current) return;
    written.current = next;
    void navigate({
      to: ".",
      replace: true,
      resetScroll: false,
      search: (current: Record<string, unknown>) => ({
        ...Object.fromEntries(
          Object.entries(current).filter(([key]) => !Object.hasOwn(rest, key)),
        ),
        ...settled,
      }),
    });
  }, [settled, rest, navigate]);

  return {
    filters,
    /** Those that narrow the list, once typing has paused: what the API is asked with. */
    settled,
    active: Object.keys(rest).some((key) => filters[key] !== rest[key]),
    set: useCallback(
      <K extends keyof T>(key: K, value: T[K]) =>
        setFilters((current) => ({ ...current, [key]: value })),
      [],
    ),
    clear: useCallback(() => setFilters(rest), [rest]),
    /** Narrows the list by these alone. */
    only: useCallback(
      (values: Partial<T>) => setFilters({ ...rest, ...values }),
      [rest],
    ),
  };
}
