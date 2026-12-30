import {
  type ComponentProps,
  createContext,
  type ReactNode,
  useContext,
} from "react";
import { cn } from "../lib/cn.ts";

const LoadingContext = createContext(false);

/** Whether a surrounding view is loading, for parts that draw differently then, such as tables. */
export function useLoading(): boolean {
  return useContext(LoadingContext);
}

/**
 * A view whose data is on its way (D-0228): it renders its real layout, usually from typed placeholder data, and every
 * part marked `data-skeleton` inside stands as a skeleton of its own size, while labels stay. Nothing in it reacts.
 */
export function Loading({
  when,
  inline = false,
  children,
}: {
  when: boolean;
  /** Stands in a line of text, where no block may. */
  inline?: boolean;
  children: ReactNode;
}) {
  const outer = useLoading();
  const Box = inline ? "span" : "div";
  return (
    <LoadingContext.Provider value={outer || when}>
      <Box
        className="contents"
        data-loading={when ? "" : undefined}
        aria-busy={when || undefined}
        inert={when}
      >
        {children}
      </Box>
    </LoadingContext.Provider>
  );
}

/** A table's row that may still be on its way while the ones above it are there. */
export function LoadingRow({
  when,
  ...props
}: ComponentProps<"tr"> & { when: boolean }) {
  const outer = useLoading();
  if (!when) return <tr {...props} />;
  return (
    <LoadingContext.Provider value={outer || when}>
      <tr {...props} data-loading="" inert />
    </LoadingContext.Provider>
  );
}

/** Text that shows data, so it turns into a skeleton while its view loads. */
export function Value({
  children,
  className,
}: {
  children: ReactNode;
  className?: string;
}) {
  return (
    // A box of its own, so values laid out as rows (a badge beside a time) still draw one skeleton.
    <span
      data-skeleton=""
      // At the line's top, so a label beside a longer value stands by its first line.
      className={cn("inline-block max-w-full align-top", className)}
    >
      {children}
    </span>
  );
}
