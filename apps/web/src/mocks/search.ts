import type {
  GroupView,
  PlayerView,
  SearchResult,
  ServerView,
} from "@ogcloud/api-client";

/** As many of each kind as the API answers with. */
const MOST = 10;

/** What ⌘K finds, as the API does: groups and servers by any part of their name, players by its start. */
export function searchIn(
  world: {
    groups: readonly GroupView[];
    servers: readonly ServerView[];
    players: readonly PlayerView[];
  },
  text: string,
): SearchResult {
  const wanted = text.toLowerCase();
  return {
    groups: world.groups
      .map(({ id }) => id)
      .filter((id) => id.includes(wanted))
      .slice(0, MOST),
    servers: world.servers
      .filter(({ displayName }) => displayName.includes(wanted))
      .slice(0, MOST),
    players: world.players
      .filter(({ name }) => name.toLowerCase().startsWith(wanted))
      .slice(0, MOST)
      .map(({ uuid, name, session }) => ({
        uuid,
        name,
        online: session != null,
      })),
  };
}
