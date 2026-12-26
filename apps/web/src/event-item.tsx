import { Card, cn, Loading, type TableFailure } from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { History, type LucideIcon } from "lucide-react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "./ago.tsx";
import { LoadFailed } from "./load-failed.tsx";
import type { ActivitySection } from "./navigation.ts";
import { useCanOpen } from "./permissions.ts";
import { placeholderAudit, placeholderRows } from "./placeholders.ts";

const LOADING_ITEMS = 3;

/** What happened, in a short list of recent events: its icon on a tint, what and why, and when. */
export function EventItem({
  icon: Icon,
  tint,
  title,
  detail,
  at,
}: {
  icon: LucideIcon;
  /** The icon's background and colour, such as `bg-success-soft text-success`. */
  tint: string;
  title: string;
  detail: string;
  at: string;
}) {
  return (
    <li className="flex items-start gap-3 py-1.5">
      <span
        aria-hidden="true"
        data-skeleton=""
        className={cn(
          "grid size-7 shrink-0 place-items-center rounded-full",
          tint,
        )}
      >
        <Icon size={14} strokeWidth={2} />
      </span>
      <span className="flex min-w-0 flex-1 flex-col items-start wrap-anywhere">
        <span data-skeleton="">{title}</span>
        <span data-skeleton="" className="text-meta text-text-3">
          {detail}
        </span>
      </span>
      {/* The padding sets it level with the title's line. */}
      <Ago at={at} className="shrink-0 pt-0.5 text-meta text-text-3" />
    </li>
  );
}

/** Recent events in a card with the way to their tab of the Activity page, newest first; [empty] says why there are none. */
export function EventsCard({
  title,
  empty,
  section,
  loading = false,
  failure,
  children,
}: {
  title: string;
  empty: string;
  /** The Activity tab that lists these events in full. */
  section: ActivitySection;
  loading?: boolean;
  /** Why the events did not load, which [empty] would hide. */
  failure?: TableFailure | undefined;
  /** The events, as [EventItem]s; none shows [empty]. */
  children: readonly ReactNode[];
}) {
  const { t } = useTranslation("web");
  const canOpen = useCanOpen("/activity");
  return (
    <Card
      title={title}
      actions={
        canOpen ? (
          <Link
            to="/activity"
            search={{ section }}
            className="inline-flex min-h-6 items-center font-label text-accent text-small hover:underline"
          >
            {t("overview.scaling.all")}
          </Link>
        ) : undefined
      }
    >
      {children.length === 0 && failure !== undefined ? (
        <LoadFailed failure={failure} />
      ) : loading ? (
        <Loading when>
          <ol className="flex flex-col">
            {placeholderRows(placeholderAudit, LOADING_ITEMS).map((entry) => (
              <EventItem
                key={entry.id}
                icon={History}
                tint="bg-surface-3 text-text-2"
                title={title}
                detail={empty}
                at={entry.occurredAt}
              />
            ))}
          </ol>
        </Loading>
      ) : children.length === 0 ? (
        <p className="text-small text-text-3">{empty}</p>
      ) : (
        <ol className="flex flex-col">{children}</ol>
      )}
    </Card>
  );
}
