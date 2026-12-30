import { useServerList } from "@ogcloud/api-client/react";
import { Mono } from "../../details.tsx";
import { ServerLink } from "../../links.tsx";
import { useCan } from "../../permissions.ts";
import { useServerName } from "./server-names.ts";

/** A server named somewhere else than among its own, which leads to its page while there is one. */
export function ServerMention({ id }: { id: string }) {
  const nameOf = useServerName();
  const servers = useServerList(undefined, {
    query: { enabled: useCan("servers:read") },
  });
  return servers.data?.data.some((server) => server.id === id) ? (
    <ServerLink id={id}>{nameOf(id)}</ServerLink>
  ) : (
    <Mono>{nameOf(id)}</Mono>
  );
}
