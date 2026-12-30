import {
  Card,
  cn,
  Loading,
  linkLook,
  type TableFailure,
  type Tone,
} from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { History, type LucideIcon } from "lucide-react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "./ago.tsx";
import { IconDisc } from "./icon-disc.tsx";
import { LoadFailed } from "./load-failed.tsx";
import type { ActivitySection } from "./navigation.ts";
import type { activitySearch } from "./pages/activity/activity-page.tsx";
import { useCanOpen } from "./permissions.ts";
import { placeholderAudit, placeholderRows } from "./placeholders.ts";

const LOADING_ITEMS = 3;

/** What happened, in a short list of recent events: its icon on a tint, what and why, and when. */
export function EventItem({
  icon,
  tone,
  title,
  detail,
  at,
  onOpen,
}: {
  icon: LucideIcon;
  tone?: Tone;
  /** What happened, or the link to whatever it is about. */
  title: ReactNode;
  detail: ReactNode;
  at: string;
  /** Shows the event in full; its title becomes the button. */
  onOpen?: () => void;
}) {
  return (
    <li className="flex items-start gap-3 py-1.5">
      <IconDisc icon={icon} size="sm" {...(tone && { tone })} />
      <span className="flex min-w-0 flex-1 flex-col items-start wrap-anywhere">
        {onOpen === undefined ? (
          <span data-skeleton="">{title}</span>
        ) : (
          <button
            type="button"
            data-skeleton=""
            onClick={onOpen}
            className="-my-0.5 cursor-pointer py-0.5 text-left hover:underline"
          >
            {title}
          </button>
        )}
        <span data-skeleton="" className="text-meta text-text-3">
          {detail}
        </span>
      </span>
      {/* The padding sets it level with the title's line. */}
      <Ago at={at} className="shrink-0 pt-0.5 text-meta text-text-3" />
    </li>
  );
}

/** How the way to all of something looks in its card's head. */
export const ALL_LINK = cn(linkLook, "text-small");

/**
 * The way from a card of recent events to the Activity tab that lists them all, for those who may open it; `narrowed`
 * holds the filters the card itself read with.
 */
export function ActivityLink({
  section,
  narrowed = {},
}: {
  section: ActivitySection;
  narrowed?: Omit<ReturnType<typeof activitySearch>, "section">;
}) {
  const { t } = useTranslation("web");
  return useCanOpen("/activity") ? (
    <Link to="/activity" search={{ ...narrowed, section }} className={ALL_LINK}>
      {t("overview.scaling.all")}
    </Link>
  ) : null;
}

/** Recent events in a card with the way to all of them, newest first; [empty] says why there are none. */
export function EventsCard({
  title,
  empty,
  all,
  loading = false,
  failure,
  children,
}: {
  title: string;
  empty: string;
  /** What leads to these events in full. */
  all: ReactNode;
  loading?: boolean;
  /** Why the events did not load, which [empty] would hide. */
  failure?: TableFailure | undefined;
  /** The events, as [EventItem]s; none shows [empty]. */
  children: readonly ReactNode[];
}) {
  return (
    <Card title={title} actions={all}>
      {children.length === 0 && failure !== undefined ? (
        <LoadFailed failure={failure} />
      ) : loading ? (
        <Loading when>
          <ol className="flex flex-col">
            {placeholderRows(placeholderAudit, LOADING_ITEMS).map((entry) => (
              <EventItem
                key={entry.id}
                icon={History}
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
