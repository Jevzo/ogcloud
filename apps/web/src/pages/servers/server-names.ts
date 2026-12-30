import { useServerList } from "@ogcloud/api-client/react";
import { useCallback } from "react";
import { NO_VALUE } from "../../format.ts";
import { useCan } from "../../permissions.ts";

const TAIL = 6;

/**
 * What a server is called wherever it is mentioned: its name, or without `servers:read` and once it is gone the last six
 * characters of its id, in which its name ended. The first ones are the time, the same for all of about a minute.
 */
export function useServerName(): (
  serverId: string | null | undefined,
) => string {
  const servers = useServerList(undefined, {
    query: { enabled: useCan("servers:read") },
  }).data?.data;
  return useCallback(
    (serverId) =>
      serverId == null
        ? NO_VALUE
        : (servers?.find((server) => server.id === serverId)?.displayName ??
          serverId.slice(-TAIL)),
    [servers],
  );
}
