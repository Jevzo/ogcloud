import type {
  AuditEntryView,
  PlayerView,
  SessionView,
} from "@ogcloud/api-client";
import {
  useLogAudit,
  usePlayerGet,
  useServerList,
} from "@ogcloud/api-client/react";
import {
  Button,
  cn,
  FactTile,
  Loading,
  MoreMenu,
  PageHeader,
  type Tone,
  Value,
} from "@ogcloud/ui";
import { Link, useParams } from "@tanstack/react-router";
import {
  ArrowRightLeft,
  Crown,
  Download,
  Gavel,
  History,
  type LucideIcon,
  StickyNote,
  UserX,
} from "lucide-react";
import { Trans, useTranslation } from "react-i18next";
import { ActorName } from "../../actor.tsx";
import { useActionName } from "../../audit-action.ts";
import { PlayerBody } from "../../avatar.tsx";
import { useLeaveDeleted } from "../../delete-action.tsx";
import { DetailPage } from "../../detail-page.tsx";
import { DetailRow, Unknown } from "../../details.tsx";
import { loadFailure } from "../../errors.ts";
import { ActivityLink, EventItem, EventsCard } from "../../event-item.tsx";
import { useFormat } from "../../format.ts";
import { IdentityCard } from "../../identity-card.tsx";
import { RECORD_LINK } from "../../links.tsx";
import { PageColumns } from "../../page-columns.tsx";
import { useCan } from "../../permissions.ts";
import { placeholderPlayer } from "../../placeholders.ts";
import { LIVE_REFRESH_MS } from "../../timing.ts";
import { PlayerCases } from "../cases/player-cases.tsx";
import { PlayerHistory } from "../moderation/player-history.tsx";
import { PlayerNotes } from "../moderation/player-notes.tsx";
import {
  StandingBadges,
  StandingNotes,
  useStanding,
} from "../moderation/player-standing.tsx";
import { usePunishmentActions } from "../moderation/punishment-actions.tsx";
import { SecondAccounts } from "../moderation/second-accounts.tsx";
import { TablistEntryChip, useRank } from "../permissions/rank-look.tsx";
import { usePrivacyActions } from "../privacy/privacy-actions.tsx";
import { useEveryUser } from "../users/every-user.ts";
import { OnlineBadge } from "./online-badge.tsx";
import { usePlayerActions } from "./player-actions.tsx";

// About as tall as the tiles beside it with the box's padding.
const BODY_WIDTH = 64;
const RECENT_CHANGES = 6;
// Punishments and notes have cards of their own, so enough is read to leave them out.
const READ_CHANGES = 30;
const HAS_ITS_CARD = /\/(punishments|notes)(\/|$)/;

/** A player as the game shows them, where they are, their rank, and what was changed about them (D-0238). */
export function PlayerPage() {
  const { t } = useTranslation("web");
  const { playerId } = useParams({ from: "/app/players/$playerId" });
  const player = usePlayerGet(playerId, {
    query: { refetchInterval: LIVE_REFRESH_MS },
  });
  const actions = usePlayerActions();
  const punishments = usePunishmentActions();
  const standing = useStanding(playerId);
  const privacy = usePrivacyActions(useLeaveDeleted("/players"));

  return (
    <DetailPage
      area="players"
      icon={UserX}
      query={player}
      subject={player.data?.data}
      placeholder={placeholderPlayer}
      idOf={({ uuid }) => uuid}
      waits={standing === undefined}
    >
      {(view, loading) => {
        const online = view.session != null;
        const ref = {
          uuid: view.uuid,
          name: view.name,
          permissionGroupId: view.permissionGroupId,
          online,
          serverId: view.session?.serverId ?? undefined,
        };
        return (
          <div className="flex flex-col gap-6">
            <PageHeader
              title={<Value>{view.name}</Value>}
              badges={
                <>
                  <OnlineBadge online={online} />
                  <StandingBadges standing={standing} />
                </>
              }
              actions={
                <>
                  <MoreMenu
                    groups={[
                      privacy.itemsFor({
                        kind: "player",
                        id: view.uuid,
                        name: view.name,
                      }),
                    ]}
                  />
                  {actions.can.punish(ref) ? (
                    <Button
                      icon={Gavel}
                      onClick={() => actions.open("punish", ref)}
                    >
                      {t("players.actions.punish")}
                    </Button>
                  ) : null}
                  {actions.can.move && online ? (
                    <Button
                      icon={ArrowRightLeft}
                      onClick={() => actions.open("transfer", ref)}
                    >
                      {t("players.actions.transfer")}
                    </Button>
                  ) : null}
                  {actions.can.rank ? (
                    <Button
                      kind="primary"
                      icon={Crown}
                      onClick={() => actions.open("rank", ref)}
                    >
                      {t("players.actions.rank")}
                    </Button>
                  ) : null}
                </>
              }
            />
            <StandingNotes standing={standing} actions={punishments} />
            {/* The player's skin stands across the page beside what matters about them now (D-0238). */}
            <section className="grid grid-cols-[auto_minmax(0,1fr)] items-center gap-6 rounded-card border border-border-subtle bg-surface-2 p-4">
              <figure className="m-0 grid place-items-center px-4">
                <PlayerBody
                  uuid={loading ? undefined : view.uuid}
                  width={BODY_WIDTH}
                />
              </figure>
              <PlayerFacts view={view} />
            </section>
            <PageColumns
              aside={
                <>
                  <SecondAccounts uuid={view.uuid} enabled={!loading} />
                  <PlayerNotes uuid={view.uuid} enabled={!loading} />
                  <PlayerIdentity view={view} />
                </>
              }
            >
              <PlayerHistory
                uuid={view.uuid}
                name={view.name}
                enabled={!loading}
                actions={punishments}
              />
              <PlayerCases
                uuid={view.uuid}
                name={view.name}
                enabled={!loading}
              />
              <RecentChanges uuid={view.uuid} enabled={!loading} />
            </PageColumns>
            {actions.dialogs}
            {punishments.dialogs}
            {privacy.dialogs}
          </div>
        );
      }}
    </DetailPage>
  );
}

/**
 * How long they are on and where, or when they were last seen; since when the network knows them; and their rank as
 * their 1.16+ tablist entry shows it, with when it ends.
 */
function PlayerFacts({ view }: { view: PlayerView }) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const now = Date.now();
  const session = view.session ?? null;
  const canSeeServers = useCan("servers:read");
  const at = (iso: string) => format.dateTime(new Date(iso));
  const rank = useRank(view.permissionGroupId);

  return (
    // Offline drops the session's two tiles for one, so the row keeps no empty column.
    <div
      className={cn(
        "grid gap-6",
        session !== null && canSeeServers ? "grid-cols-4" : "grid-cols-3",
      )}
    >
      {session === null ? (
        <FactTile
          label={t("players.columns.lastSeen")}
          value={format.ago(new Date(view.lastSeenAt), now)}
          caption={at(view.lastSeenAt)}
        />
      ) : (
        <>
          <FactTile
            label={t("players.detail.connectedFor")}
            value={format.since(new Date(session.connectedAt), now)}
            caption={t("players.detail.since", {
              at: at(session.connectedAt),
            })}
          />
          {canSeeServers ? <ServerTile session={session} /> : null}
        </>
      )}
      <FactTile
        label={t("players.detail.knownFor")}
        value={format.since(new Date(view.firstSeenAt), now)}
        caption={t("players.detail.firstSeen", { at: at(view.firstSeenAt) })}
      />
      <FactTile
        label={t("players.columns.rank")}
        value={
          rank.display === undefined ? (
            rank.name
          ) : (
            <TablistEntryChip display={rank.display} name={view.name} />
          )
        }
        caption={
          view.rankExpiresAt == null
            ? t("players.detail.permanent")
            : t("players.detail.rankUntil", { at: at(view.rankExpiresAt) })
        }
      />
    </div>
  );
}

/** The server a player is on, or the proxy while they are on none. */
function ServerTile({ session }: { session: SessionView }) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const servers = useServerList(undefined, {
    query: { refetchInterval: LIVE_REFRESH_MS },
  });
  const all = servers.data?.data;
  const server = all?.find((candidate) => candidate.id === session.serverId);
  const proxy = all?.find((candidate) => candidate.id === session.proxyId);
  return (
    <Loading when={servers.isPending}>
      <FactTile
        label={t("players.detail.onServer")}
        value={
          server === undefined ? (
            <Unknown />
          ) : (
            <Link
              to="/servers/$serverId"
              params={{ serverId: server.id }}
              // A step smaller than the other tiles, so that a whole name fits on a laptop.
              className="font-mono text-heading hover:underline"
            >
              {server.displayName}
            </Link>
          )
        }
        caption={
          server !== undefined
            ? t("players.detail.serverCaption", {
                group: server.groupId,
                players: format.number(server.players),
                max: format.number(server.maxPlayers),
              })
            : servers.isPending || proxy !== undefined
              ? t("players.detail.via", { proxy: proxy?.displayName })
              : undefined
        }
      />
    </Loading>
  );
}

const CHANGES: readonly {
  match: RegExp;
  icon: LucideIcon;
  tone: Tone;
}[] = [
  {
    match: /\/rank$/,
    icon: Crown,
    tone: "info",
  },
  {
    match: /\/transfer$/,
    icon: ArrowRightLeft,
    tone: "info",
  },
  {
    match: /\/punishments(\/|$)/,
    icon: Gavel,
    tone: "warning",
  },
  {
    match: /\/notes(\/|$)/,
    icon: StickyNote,
    tone: "neutral",
  },
  {
    match: /^GET \/api\/v1\/privacy\//,
    icon: Download,
    tone: "neutral",
  },
];

/** What was done to the player through the API or in game, newest first, from the audit log (D-0213). */
function RecentChanges({ uuid, enabled }: { uuid: string; enabled: boolean }) {
  const { t } = useTranslation("web");
  const canRead = useCan("logs:read");
  const seesModeration = useCan("moderation:read");
  const audit = useLogAudit(
    { targetId: uuid, limit: READ_CHANGES },
    { query: { enabled: enabled && canRead } },
  );
  if (!canRead) return null;
  const entries = (audit.data?.data.items ?? [])
    .filter(({ action }) => !seesModeration || !HAS_ITS_CARD.test(action))
    .slice(0, RECENT_CHANGES);
  return (
    <EventsCard
      title={t("players.detail.changes.title")}
      empty={t(
        // What has a card of its own on this page may have pushed the rest out of what was read.
        audit.data?.data.items.length === 0
          ? "players.detail.changes.empty"
          : "players.detail.changes.emptyLately",
      )}
      all={<ActivityLink section="audit" narrowed={{ targetId: uuid }} />}
      loading={audit.isPending}
      failure={loadFailure(audit, t)}
    >
      {entries.map((entry) => (
        <ChangeItem key={entry.id} entry={entry} />
      ))}
    </EventsCard>
  );
}

function ChangeItem({ entry }: { entry: AuditEntryView }) {
  const { t } = useTranslation("web");
  const nameOf = useActionName();
  const change = CHANGES.find(({ match }) => match.test(entry.action));
  return (
    <EventItem
      icon={change?.icon ?? History}
      tone={change?.tone ?? "neutral"}
      title={nameOf(entry.action)}
      detail={
        <Trans
          t={t}
          i18nKey="players.detail.changes.by"
          components={{ actor: <ActorName actor={entry.actor} /> }}
        />
      }
      at={entry.occurredAt}
    />
  );
}

/** The UUID to copy, and the dashboard user who linked this player, for those who may see users (D-0106). */
function PlayerIdentity({ view }: { view: PlayerView }) {
  const { t } = useTranslation("web");
  const canReadUsers = useCan("users:read");
  const users = useEveryUser(canReadUsers);
  const linked = users.data?.find(
    (user) => user.linkedPlayerUuid === view.uuid,
  );
  return (
    <IdentityCard label={t("players.detail.uuid")} id={view.uuid}>
      {linked === undefined ? undefined : (
        <DetailRow label={t("players.detail.dashboardUser")}>
          <Link
            to="/users/$userId"
            params={{ userId: linked.id }}
            className={RECORD_LINK}
          >
            {linked.username}
          </Link>
        </DetailRow>
      )}
    </IdentityCard>
  );
}
