import {
  getPlayerGetQueryKey,
  getPlayerKnownQueryKey,
  getPlayerOnlineQueryKey,
  usePlayerGet,
  useRankSet,
} from "@ogcloud/api-client/react";
import {
  ActionDialog,
  DateTimePicker,
  Field,
  PERMANENT,
  Select,
  useOnOpen,
} from "@ogcloud/ui";
import { useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { loadFailure, useSend } from "../../errors.ts";
import { LoadFailed } from "../../load-failed.tsx";
import { invalidatePaths } from "../../queries.ts";
import { SECOND_MS, SESSION_FOLLOWS_MS } from "../../timing.ts";
import { useRank, useRanks } from "../permissions/ranks.ts";

// The API takes v1's duration text (D-0102); whole seconds until the chosen time say the same.
const PERMANENT_DURATION = "-1";

function durationUntil(until: Date | null, now: number): string {
  if (until === PERMANENT) return PERMANENT_DURATION;
  return `${Math.max(1, Math.round((until.getTime() - now) / SECOND_MS))}s`;
}

/** When a rank ends, for a picker that only takes times ahead; one that is over ends no more. */
function endOf(expiresAt: string | null | undefined): Date | null {
  const end = expiresAt == null ? PERMANENT : new Date(expiresAt);
  return end !== PERMANENT && end.getTime() > Date.now() ? end : PERMANENT;
}

interface RankDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  player: { uuid: string; name: string; permissionGroupId: string };
}

/** Gives a player a rank, permanently or until a time; online players get it at once. */
export function RankDialog({ open, onOpenChange, player }: RankDialogProps) {
  const { t } = useTranslation("web");
  const client = useQueryClient();
  const ranks = useRanks();
  // Starts from the rank as it is, end included, or confirming would make a temporary one permanent.
  const current = usePlayerGet(player.uuid, { query: { enabled: open } });
  const [chosenGroup, setGroup] = useState<string>();
  const [chosenEnd, setUntil] = useState<Date | null>();
  useOnOpen(open, () => {
    setGroup(undefined);
    setUntil(undefined);
  });
  const known = current.data?.data;
  const group =
    chosenGroup ?? known?.permissionGroupId ?? player.permissionGroupId;
  const until =
    chosenEnd === undefined ? endOf(known?.rankExpiresAt) : chosenEnd;
  const failure = known === undefined ? loadFailure(current, t) : undefined;
  const reload = () =>
    invalidatePaths(client, [
      getPlayerOnlineQueryKey()[0],
      getPlayerKnownQueryKey()[0],
      getPlayerGetQueryKey(player.uuid)[0],
    ]);
  const setRank = useRankSet({
    mutation: {
      onSuccess: () => void setTimeout(reload, SESSION_FOLLOWS_MS),
      onSettled: reload,
    },
  });

  const rank = useRank(group);
  const unchanged =
    group === known?.permissionGroupId && chosenEnd === undefined;
  const send = useSend(setRank.mutateAsync, {
    record: () => player.name,
    done: t("players.rank.done", { name: player.name, rank: rank.name }),
  });

  return (
    <ActionDialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("players.rank.title", { name: player.name })}
      description={t("players.rank.description")}
      submitLabel={t("players.rank.submit")}
      onSubmit={() =>
        unchanged
          ? undefined
          : send({
              uuid: player.uuid,
              data: {
                permissionGroupId: group,
                duration: durationUntil(until, Date.now()),
              },
            })
      }
      disabled={known === undefined}
    >
      {failure === undefined ? null : <LoadFailed failure={failure} />}
      <Field label={t("fields.rank")}>
        {(control) => (
          <Select
            {...control}
            options={ranks.map((candidate) => ({
              value: candidate.id,
              label: candidate.settings.name,
              hint: candidate.id,
            }))}
            value={group}
            onValueChange={setGroup}
          />
        )}
      </Field>
      <Field label={t("players.rank.until")} hint={t("players.rank.untilHint")}>
        {(control) => (
          <DateTimePicker
            {...control}
            value={until}
            onChange={setUntil}
            now={new Date()}
            allowPermanent
          />
        )}
      </Field>
    </ActionDialog>
  );
}
