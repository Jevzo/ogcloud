import { usePlayerGet, useUserGet } from "@ogcloud/api-client/react";
import { cn, Loading, useLoading, Value } from "@ogcloud/ui";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { HttpStatus, statusOf } from "./http.ts";
import { ClientLink, PlayerLink, UserLink } from "./links.tsx";
import { useCan, useMe } from "./permissions.ts";
import { HOUR_MS } from "./timing.ts";

// Whoever is gone stays gone; a read that failed would otherwise go out again on every visit.
const mayBeThere = ({ state }: { state: { error: unknown } }) =>
  statusOf(state.error) !== HttpStatus.NOT_FOUND;
// Names change rarely, and a page of changes holds the same few again and again.
const NAMED = {
  staleTime: HOUR_MS,
  gcTime: HOUR_MS,
  retry: false,
  retryOnMount: mayBeThere,
  refetchOnWindowFocus: mayBeThere,
} as const;
/** As wide as a name, under a skeleton. */
const SOMEBODY = "somebody";
// What an erasure leaves in place of a person's id (Pseudonymizer.kt).
const ERASED = "erased-";

/**
 * Who did something, by name and leading to them (D-0379), from what the API records, such as `user:<id>`. The id
 * stands in where the role may not see them or they are gone.
 */
export function ActorName({ actor }: { actor: string }) {
  const { t } = useTranslation("web");
  const placeholder = useLoading();
  const [type, id] = partsOf(actor);
  // A row still loading names nobody, whom the API would be asked about for nothing.
  if (placeholder) return <Value>{SOMEBODY}</Value>;
  if (id.startsWith(ERASED)) return t("actors.erased");
  switch (type) {
    case "user":
      return <UserName id={id} />;
    case "player":
      return <PlayerName uuid={id} />;
    case "client":
      return <ClientLink id={id} />;
    case "system":
      return t("actors.system");
    default:
      return <span className="font-mono">{actor}</span>;
  }
}

function partsOf(actor: string): [type: string, id: string] {
  const colon = actor.indexOf(":");
  return [actor.slice(0, colon), actor.slice(colon + 1)];
}

function UserName({ id }: { id: string }) {
  const me = useMe();
  const own = id === me.id;
  const user = useUserGet(id, {
    query: { ...NAMED, enabled: useCan("users:read") && !own },
  });
  return (
    <Named
      id={id}
      name={own ? me.username : user.data?.data.username}
      loading={user.isLoading}
    >
      {(name) => <UserLink id={id}>{name}</UserLink>}
    </Named>
  );
}

function PlayerName({ uuid }: { uuid: string }) {
  const player = usePlayerGet(uuid, {
    query: { ...NAMED, enabled: useCan("players:read") },
  });
  return (
    <Named id={uuid} name={player.data?.data.name} loading={player.isLoading}>
      {(name) => <PlayerLink uuid={uuid}>{name}</PlayerLink>}
    </Named>
  );
}

function Named({
  id,
  name,
  loading,
  children,
}: {
  id: string;
  name: string | undefined;
  loading: boolean;
  children: (name: string) => ReactNode;
}) {
  if (name !== undefined) return children(name);
  return (
    <Loading inline when={loading}>
      <Value className={cn(!loading && "font-mono")}>
        {loading ? SOMEBODY : id}
      </Value>
    </Loading>
  );
}
