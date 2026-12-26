import type { LucideIcon } from "lucide-react";
import { type ReactNode, useEffect, useRef } from "react";
import { cn } from "../lib/cn.ts";
import type { Tone } from "./badge.tsx";
import { useLoading } from "./loading.tsx";

interface PageHeaderProps {
  /** The page's name, or the subject's: a detail page wraps it in `Value`, so it loads as a skeleton. */
  title: ReactNode;
  /** The subject's state beside its name, such as a server's Running. */
  badges?: ReactNode;
  /** The page's actions, right-aligned with the primary one last (D-0210). */
  actions?: ReactNode;
}

/** The page's title, which the browser's tab takes too, so several of them and the history can be told apart. */
function PageHeading({
  className,
  children,
}: {
  className: string;
  children: ReactNode;
}) {
  const heading = useRef<HTMLHeadingElement>(null);
  const loading = useLoading();
  // After every render, since a title is more than text and may change with what it names.
  useEffect(() => {
    const name = heading.current?.textContent;
    if (!loading && name) document.title = documentTitle(name);
  });
  return (
    <h1 ref={heading} id={PAGE_TITLE_ID} className={className}>
      {children}
    </h1>
  );
}

/** A page's title, state and actions; no subtitle, since the page itself says what it holds (D-0228). */
export function PageHeader({ title, badges, actions }: PageHeaderProps) {
  return (
    <div className="flex min-h-button-lg flex-wrap items-center gap-3">
      <div className="flex min-w-60 flex-1 items-center gap-3">
        <PageHeading className="min-w-0 text-title wrap-anywhere">
          {title}
        </PageHeading>
        {badges}
      </div>
      {actions === undefined ? null : (
        <div className="flex items-center gap-2">{actions}</div>
      )}
    </div>
  );
}

/** The page's title, for whatever goes by its name; a page has one. */
export const PAGE_TITLE_ID = "page-title";

/** What the browser's tab says while a page shows [name]. */
export function documentTitle(name: string): string {
  return `${name} · OgCloud`;
}

interface CardProps {
  /** A target for in-page links; the card scrolls into view below the sticky top bar. */
  id?: string | undefined;
  title?: ReactNode;
  /** Small actions or links on the right of the title. */
  actions?: ReactNode;
  /** Tables reach the card's edges, clipped to its corners; everything else gets the card's padding. */
  flush?: boolean;
  className?: string;
  children: ReactNode;
}

export function Card({
  id,
  title,
  actions,
  flush = false,
  className,
  children,
}: CardProps) {
  const header = title !== undefined || actions !== undefined;
  return (
    <section
      id={id}
      className={cn(
        "min-w-0 rounded-card border border-border-subtle bg-surface shadow-card",
        // A flush card's title starts as far down as any other card's, so titles side by side line up; without one the
        // card is its table, and ends with the last row.
        flush
          ? cn(
              "overflow-hidden",
              header ? "pt-4 pb-3" : "[&_tbody>tr:last-child>td]:border-b-0",
            )
          : "p-4",
        className,
      )}
    >
      {!header ? null : (
        <div className={cn("mb-3 flex items-center gap-2", flush && "px-4")}>
          <h2 className="flex-1 text-heading">{title}</h2>
          {/* Small buttons and switches overhang the title's line, so every card's header is as tall as its title. */}
          {actions === undefined ? null : (
            <div className="-my-1 flex items-center gap-2">{actions}</div>
          )}
        </div>
      )}
      {children}
    </section>
  );
}

interface EmptyStateProps {
  icon: LucideIcon;
  title: ReactNode;
  description: ReactNode;
  action?: ReactNode;
  /** It stands in for the whole page, so its title is the page's. */
  wholePage?: boolean;
}

/** An empty list says what belongs there and offers the first step. */
export function EmptyState({
  icon: Icon,
  title,
  description,
  action,
  wholePage = false,
}: EmptyStateProps) {
  return (
    <div className="grain flex flex-col items-center gap-2 rounded-card border border-border-strong border-dashed px-5 py-7 text-center">
      <span
        aria-hidden="true"
        className="grid size-11 place-items-center rounded-full border border-border-subtle bg-surface text-text-2 shadow-raised"
      >
        <Icon size={22} strokeWidth={1.75} />
      </span>
      {wholePage ? (
        <PageHeading className="text-heading">{title}</PageHeading>
      ) : (
        <span className="text-heading">{title}</span>
      )}
      <span className="max-w-sm text-text-2">{description}</span>
      {action === undefined ? null : <div className="mt-1.5">{action}</div>}
    </div>
  );
}

const NOTE_TONES = {
  success: { ground: "bg-success-soft", icon: "text-success" },
  warning: { ground: "bg-warning-soft", icon: "text-warning" },
  danger: { ground: "bg-danger-soft", icon: "text-danger" },
  info: { ground: "bg-info-soft", icon: "text-info" },
} satisfies Partial<Record<Tone, { ground: string; icon: string }>>;

interface NoteProps {
  tone: keyof typeof NOTE_TONES;
  icon: LucideIcon;
  children: ReactNode;
  action?: ReactNode;
}

/** A message inside a page, such as the warning before changing a running STATIC group's template (D-0123). */
export function Note({ tone, icon: Icon, children, action }: NoteProps) {
  return (
    <div
      role="note"
      className={cn(
        "flex flex-wrap items-center gap-2.5 rounded-control px-3.5 py-3",
        NOTE_TONES[tone].ground,
      )}
    >
      {/* The icon stays by the message's first line, and both stand level with the button; in a narrow card it goes below. */}
      <div className="flex min-w-0 flex-1 basis-64 gap-2.5">
        <Icon
          aria-hidden="true"
          size={16}
          strokeWidth={1.75}
          className={cn("mt-0.5 shrink-0", NOTE_TONES[tone].icon)}
        />
        <div className="min-w-0 flex-1">{children}</div>
      </div>
      {action === undefined ? null : <div className="ml-auto">{action}</div>}
    </div>
  );
}
