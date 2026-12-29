import { Button, EmptyState, Loading } from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { type LucideIcon, RotateCw } from "lucide-react";
import { Fragment, type ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { messageOf } from "./errors.ts";
import { HttpStatus, statusOf } from "./http.ts";

/** A list whose entries have pages of their own; its path and its texts go by this name. */
type Area =
  | "servers"
  | "groups"
  | "players"
  | "permissions"
  | "npcs"
  | "portals"
  | "moderation"
  | "chatRules"
  | "cases"
  | "users"
  | "roles"
  | "clients";

/** Where a list is that is no page of its own. */
const LISTS = {
  chatRules: { to: "/moderation", search: { section: "rules" } },
} as const;

interface SubjectQuery {
  data: unknown;
  error: unknown;
  refetch: () => unknown;
}

/** Whether a page has no subject to show: it never loaded, or is gone since. */
export function isUnavailable({
  data,
  error,
}: Omit<SubjectQuery, "refetch">): boolean {
  return (
    error !== null &&
    (data === undefined || statusOf(error) === HttpStatus.NOT_FOUND)
  );
}

interface DetailFallbackProps {
  area: Area;
  icon: LucideIcon;
  query: SubjectQuery;
  /** The subject is known not to exist, such as when it is missing from a list that loaded. */
  missing?: boolean;
}

/** Why a detail page's subject is missing, with the way back, or failed to load, with another try too. */
export function DetailFallback({
  area,
  icon,
  query,
  missing = false,
}: DetailFallbackProps) {
  const { t } = useTranslation("web");
  const gone = missing || statusOf(query.error) === HttpStatus.NOT_FOUND;
  const back = (
    <Link
      {...(area === "chatRules" ? LISTS[area] : { to: `/${area}` })}
      className="font-label text-accent"
    >
      {t(`${area}.detail.back`)}
    </Link>
  );
  return (
    <EmptyState
      wholePage
      icon={icon}
      title={t(gone ? `${area}.detail.gone` : `${area}.detail.failed`)}
      description={
        gone ? t(`${area}.detail.goneDescription`) : messageOf(query.error, t)
      }
      action={
        gone ? (
          back
        ) : (
          <span className="inline-flex items-center gap-4">
            <Button icon={RotateCw} onClick={() => void query.refetch()}>
              {t("errors.retry")}
            </Button>
            {back}
          </span>
        )
      }
    />
  );
}

interface DetailPageProps<T> extends Omit<DetailFallbackProps, "missing"> {
  /** What the query found, itself or in the list it read. */
  subject: T | undefined;
  placeholder: T;
  idOf: (subject: T) => string;
  children: (subject: T) => ReactNode;
}

/** A page that edits one thing: skeletons while it loads, then its editor, or why there is nothing to edit. */
export function DetailPage<T>({
  area,
  icon,
  query,
  subject,
  placeholder,
  idOf,
  children,
}: DetailPageProps<T>) {
  const missing = subject === undefined && query.data !== undefined;
  if (missing || isUnavailable(query)) {
    return (
      <DetailFallback area={area} icon={icon} query={query} missing={missing} />
    );
  }
  return (
    <Loading when={subject === undefined}>
      {/* A new key when the data arrives, so the form starts from it rather than from the placeholder. */}
      <Fragment
        key={subject === undefined ? "loading" : `loaded:${idOf(subject)}`}
      >
        {children(subject ?? placeholder)}
      </Fragment>
    </Loading>
  );
}
