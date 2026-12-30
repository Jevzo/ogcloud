import type { AuditEntryView } from "@ogcloud/api-client";
import { Link } from "@tanstack/react-router";
import type { ParseKeys } from "i18next";
import { type ReactNode, useMemo } from "react";
import { useTranslation } from "react-i18next";
import { ActorName } from "./actor.tsx";
import { Mono } from "./details.tsx";
import { ClientLink, GroupLink, MENTION_LINK } from "./links.tsx";
import type { NavPath } from "./navigation.ts";
import { ServerMention } from "./pages/servers/server-mention.tsx";
import { useCanOpen } from "./permissions.ts";
import type { RecordPage } from "./record-drawer.tsx";

/** Records that go by their id in the log; its words for them are the API's paths (AuditInterceptor.kt). */
const PAGES: Readonly<
  Record<string, { list: NavPath; page: (id: string) => RecordPage }>
> = {
  "permission-groups": {
    list: "/permissions",
    page: (id) => ({
      to: "/permissions/$permissionGroupId",
      params: { permissionGroupId: id },
    }),
  },
  npcs: {
    list: "/npcs",
    page: (id) => ({ to: "/npcs/$npcId", params: { npcId: id } }),
  },
  portals: {
    list: "/portals",
    page: (id) => ({ to: "/portals/$portalId", params: { portalId: id } }),
  },
  cases: {
    list: "/cases",
    page: (id) => ({ to: "/cases/$caseId", params: { caseId: id } }),
  },
  "punishment-templates": {
    list: "/moderation",
    page: (id) => ({
      to: "/moderation/templates/$templateId",
      params: { templateId: id },
    }),
  },
  "chat-rules": {
    list: "/moderation",
    page: (id) => ({
      to: "/moderation/rules/$ruleId",
      params: { ruleId: id },
    }),
  },
  roles: {
    list: "/roles",
    page: (id) => ({ to: "/roles/$roleId", params: { roleId: id } }),
  },
};

// The record itself, not something that belongs to it, such as a group's template.
const DELETED = /^DELETE \/api\/v1\/[^/]+\/\{[^/}]+\}$/;
const CREATED = /^POST \/api\/v1\/[^/]+$/;
const UUID = /^[\da-f]{8}(-[\da-f]{4}){3}-[\da-f]{12}$/i;
const TAIL = 6;

type Entry = Pick<
  AuditEntryView,
  "action" | "targetType" | "targetId" | "metadata"
>;

/** Every kind of record the log names, by its name here, to pick from. */
export function useTargetOptions(): { value: string; label: string }[] {
  const { t } = useTranslation("web");
  return useMemo(
    () =>
      Object.entries(t("activity.targets", { returnObjects: true }))
        .map(([value, label]) => ({ value, label }))
        .sort((a, b) => a.label.localeCompare(b.label, "en")),
    [t],
  );
}

/** What was changed: its kind and its name, which leads to it for those who may open it, as long as it is there. */
export function AuditTarget({ entry }: { entry: Entry }) {
  const { t } = useTranslation("web");
  const kind = kindOf(entry);
  const name = nameOf({ ...entry, targetType: kind });
  return (
    <>
      {/* A kind newer than this dashboard goes by the API's word. */}
      {t(`activity.targets.${kind}` as ParseKeys<"web">, {
        defaultValue: kind,
      })}
      {name === null ? null : <> {name}</>}
    </>
  );
}

/** What was changed; personal data and the first owner are a player's or a user's. */
function kindOf({ targetType, action }: Entry): string {
  if (targetType === "setup") return "users";
  if (targetType !== "privacy") return targetType;
  return action.includes("/players/") ? "players" : "users";
}

function nameOf(entry: Entry): ReactNode {
  const { targetType, targetId: id, action } = entry;
  if (id === "") return null;
  switch (targetType) {
    case "groups":
      return DELETED.test(action) ? id : <GroupLink id={id} />;
    case "servers":
      return <ServerMention id={id} />;
    case "players":
    case "users":
      return <ActorName actor={`${targetType.slice(0, -1)}:${id}`} />;
    case "oauth-clients":
      return <ClientLink id={id} />;
    // They reach everything of their kind, or only what their kind says already.
    case "commands":
    case "me":
      return null;
    default:
      return <RecordMention entry={entry} />;
  }
}

function RecordMention({ entry }: { entry: Entry }) {
  const { targetType, targetId: id, action, metadata } = entry;
  const kind = PAGES[targetType];
  const canOpen = useCanOpen(kind?.list ?? "/");
  // Only what was created or deleted is named; what was changed says how its name changed.
  const written =
    CREATED.test(action) || DELETED.test(action) ? metadata.name : undefined;
  const name = written ?? (UUID.test(id) ? <Mono>{id.slice(-TAIL)}</Mono> : id);
  return kind === undefined || !canOpen || DELETED.test(action) ? (
    name
  ) : (
    <Link {...kind.page(id)} className={MENTION_LINK}>
      {name}
    </Link>
  );
}
