import { Button, EmptyState, Loading, linkLook } from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { type LucideIcon, RotateCw } from "lucide-react";
import { Fragment, type ReactNode, useRef } from "react";
import { useTranslation } from "react-i18next";
import { messageOf } from "./errors.ts";
import { HttpStatus, statusOf } from "./http.ts";
import { CHAT_RULE_LIST } from "./navigation.ts";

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

interface SubjectQuery {
  data: unknown;
  error: unknown;
  refetch: () => unknown;
}

/** Whether a page has no subject to show: it never loaded, or is gone since. */
function isUnavailable({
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
function DetailFallback({
  area,
  icon,
  query,
  missing = false,
}: DetailFallbackProps) {
  const { t } = useTranslation("web");
  const gone = missing || statusOf(query.error) === HttpStatus.NOT_FOUND;
  const back = (
    <Link
      {...(area === "chatRules" ? CHAT_RULE_LIST : { to: `/${area}` })}
      className={linkLook}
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
              {t("actions.retry")}
            </Button>
            {back}
          </span>
        )
      }
    />
  );
}

interface WhenLoadedProps<T> {
  /** What the query found, itself or in the list it read. */
  subject: T | undefined;
  placeholder: T;
  /** Tells one record from the next; left out for what there is only one of. */
  idOf?: (subject: T) => string;
  children: (subject: T, loading: boolean) => ReactNode;
}

/** Shows something once it is loaded, and its skeleton from the placeholder until then (D-0228). */
export function WhenLoaded<T>({
  subject,
  placeholder,
  idOf = () => "",
  children,
}: WhenLoadedProps<T>) {
  const loading = subject === undefined;
  return (
    <Loading when={loading}>
      {/* A new key when the data arrives, so a form starts from it rather than from the placeholder. */}
      <Fragment key={loading ? "loading" : `loaded:${idOf(subject)}`}>
        {children(subject ?? placeholder, loading)}
      </Fragment>
    </Loading>
  );
}

interface DetailPageProps<T>
  extends Omit<DetailFallbackProps, "missing">,
    WhenLoadedProps<T> {
  idOf: (subject: T) => string;
  /**
   * What decides whether a note stands above the page is still on its way, so nothing moves down once it is known. It
   * holds back only a record that was not shown yet: a page on screen may hold edits.
   */
  waits?: boolean;
}

/** The page of one record: its skeleton while it loads, then the record, or why there is none and the way back. */
export function DetailPage<T>({
  area,
  icon,
  query,
  subject,
  waits = false,
  ...loaded
}: DetailPageProps<T>) {
  const id = subject === undefined ? undefined : loaded.idOf(subject);
  const shownId = useRef<string>(undefined);
  if (!waits) shownId.current = id;
  const holdsBack = id !== shownId.current;
  const missing = subject === undefined && query.data !== undefined;
  if (missing || isUnavailable(query)) {
    return (
      <DetailFallback area={area} icon={icon} query={query} missing={missing} />
    );
  }
  return <WhenLoaded {...loaded} subject={holdsBack ? undefined : subject} />;
}
