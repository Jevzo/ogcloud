import {
  getPlayerOnlineQueryKey,
  getPunishmentListQueryKey,
} from "@ogcloud/api-client/react";
import { useQueryClient } from "@tanstack/react-query";
import { useCallback } from "react";
import { invalidatePaths } from "../../queries.ts";
import { SESSION_FOLLOWS_MS } from "../../timing.ts";

const [PUNISHMENTS] = getPunishmentListQueryKey();
// A player's own reads stand below their address, and a kick or ban ends their session.
const PLAYERS = getPlayerOnlineQueryKey()[0].replace(/\/online$/, "");

/** Reads the punishments and what is shown of players again, after one of them was punished or let off. */
export function useRereadPunishments(): () => Promise<void> {
  const client = useQueryClient();
  return useCallback(() => {
    setTimeout(
      () => void invalidatePaths(client, [PLAYERS]),
      SESSION_FOLLOWS_MS,
    );
    return invalidatePaths(client, [PUNISHMENTS, PLAYERS]);
  }, [client]);
}
