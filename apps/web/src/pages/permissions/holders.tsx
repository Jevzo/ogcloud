import type { PermissionGroupView } from "@ogcloud/api-client";
import { usePlayerKnown } from "@ogcloud/api-client/react";
import { Card, Loading } from "@ogcloud/ui";
import { Link } from "@tanstack/react-router";
import { Trans, useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { loadFailure } from "../../errors.ts";
import { ALL_LINK } from "../../event-item.tsx";
import { PlayerLink } from "../../links.tsx";
import { LoadFailed } from "../../load-failed.tsx";
import { useCan } from "../../permissions.ts";
import { placeholderPlayer } from "../../placeholders.ts";

const LISTED = 8;
const NAMED = 3;

/** The first few players who have a rank, for a role that may see players. */
function useHolders(rank: string, limit: number) {
  const canRead = useCan("players:read");
  const players = usePlayerKnown(
    { permissionGroupId: rank, limit },
    { query: { enabled: canRead } },
  );
  return { canRead, players };
}

/** Who has a rank: the first few, and the way to all of them. */
export function HoldersCard({ rank }: { rank: string }) {
  const { t } = useTranslation("web");
  const { canRead, players } = useHolders(rank, LISTED);
  if (!canRead) return null;
  const failure = loadFailure(players, t);
  const holders = players.data?.data.items ?? [placeholderPlayer];
  return (
    <Card
      title={t("permissions.holders.title")}
      actions={
        <Link
          to="/players"
          search={{ view: "everyone", rank }}
          className={ALL_LINK}
        >
          {t("permissions.holders.all")}
        </Link>
      }
    >
      {players.data === undefined && failure !== undefined ? (
        <LoadFailed failure={failure} />
      ) : holders.length === 0 ? (
        <p className="text-small text-text-3">
          {t("permissions.holders.none")}
        </p>
      ) : (
        <Loading when={players.isPending}>
          <ul className="flex flex-col gap-1.5">
            {holders.map(({ uuid, name, rankExpiresAt }) => (
              <li
                key={uuid}
                className="flex items-center justify-between gap-3"
              >
                <span data-skeleton="">
                  <PlayerLink own uuid={uuid}>
                    {name}
                  </PlayerLink>
                </span>
                {rankExpiresAt == null ? null : (
                  <span className="text-meta text-text-3">
                    <Trans
                      t={t}
                      i18nKey="players.ends"
                      components={{
                        ago: <Ago at={rankExpiresAt} className="" />,
                      }}
                    />
                  </span>
                )}
              </li>
            ))}
          </ul>
        </Loading>
      )}
    </Card>
  );
}

/** What deleting a rank does, naming a few of those who have it (D-0102). */
export function DeleteRankNote({ rank }: { rank: PermissionGroupView }) {
  const { t, i18n } = useTranslation("web");
  const { players } = useHolders(rank.id, NAMED);
  const page = players.data?.data;
  if (page === undefined) return t("permissions.detail.deleteDescription");
  if (page.items.length === 0) return t("permissions.detail.deleteUnused");
  const names = page.items.map(({ name }) => name);
  if (page.nextCursor != null) names.push(t("permissions.detail.others"));
  return t("permissions.detail.deleteNamed", {
    who: new Intl.ListFormat(i18n.language, { type: "conjunction" }).format(
      names,
    ),
  });
}
