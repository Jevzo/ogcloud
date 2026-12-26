import { useServerList } from "@ogcloud/api-client/react";
import { useCallback } from "react";
import { useCan } from "../../permissions.ts";

const SHORT_ID = 8;

/** What a server is called where players are: its short name, or its id's start without `servers:read` or once it is gone. */
export function useServerName(): (
  serverId: string | null | undefined,
) => string {
  const servers = useServerList(undefined, {
    query: { enabled: useCan("servers:read") },
  }).data?.data;
  return useCallback(
    (serverId) =>
      serverId == null
        ? "—"
        : (servers?.find((server) => server.id === serverId)?.displayName ??
          serverId.slice(0, SHORT_ID)),
    [servers],
  );
}
