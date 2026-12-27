import type { RuntimeProfileView } from "@ogcloud/api-client";
import { Unreachable } from "@ogcloud/auth";
import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import { ModrinthUnavailable, send } from "./http.ts";

// Modrinth's public API, read from the browser (D-0268). The CSP in images/platform/web/Caddyfile names this origin.
const API = "https://api.modrinth.com/v2";
const FRESH_MS = 5 * 60_000;
const MATCHES = 8;
const CLIENT_ONLY = "unsupported";

const Packs = z.object({
  hits: z.array(
    z.object({
      project_id: z.string(),
      title: z.string(),
      description: z.string(),
      downloads: z.number(),
      server_side: z.string(),
    }),
  ),
});
const Releases = z.array(
  z.object({
    id: z.string(),
    version_number: z.string(),
    version_type: z.string(),
    date_published: z.string(),
  }),
);

export type ModrinthPack = z.infer<typeof Packs>["hits"][number];
export type ModrinthRelease = z.infer<typeof Releases>[number];

async function read<T>(
  schema: z.ZodType<T>,
  path: string,
  query: Record<string, string>,
  signal: AbortSignal,
): Promise<T> {
  const response = await send(`${API}${path}?${new URLSearchParams(query)}`, {
    signal,
    credentials: "omit",
    referrerPolicy: "no-referrer",
  }).catch((error: unknown) => {
    throw error instanceof Unreachable ? new ModrinthUnavailable(error) : error;
  });
  if (!response.ok) throw new ModrinthUnavailable(response.status);
  return schema.parse(await response.json());
}

/** The packs that match, most fitting first, with a release for the profile's loader and Minecraft version. */
export function useModrinthPacks(query: string, profile: RuntimeProfileView) {
  const loader = profile.platform.toLowerCase();
  return useQuery({
    queryKey: ["modrinth", "packs", loader, profile.version, query],
    staleTime: FRESH_MS,
    queryFn: async ({ signal }) => {
      const found = await read(
        Packs,
        "/search",
        {
          query,
          limit: String(MATCHES),
          facets: JSON.stringify([
            ["project_type:modpack"],
            [`versions:${profile.version}`],
            [`categories:${loader}`],
            ["server_side:required", "server_side:optional"],
          ]),
        },
        signal,
      );
      // The search also matches packs that had server files only in another version.
      return found.hits.filter((pack) => pack.server_side !== CLIENT_ONLY);
    },
  });
}

/** A pack's releases for the profile's loader and Minecraft version, newest first (D-0263, D-0266). */
export function useModrinthReleases(
  projectId: string | undefined,
  profile: RuntimeProfileView,
) {
  const loader = profile.platform.toLowerCase();
  return useQuery({
    queryKey: ["modrinth", "releases", loader, profile.version, projectId],
    enabled: projectId !== undefined,
    staleTime: FRESH_MS,
    queryFn: async ({ signal }) => {
      const versions = await read(
        Releases,
        `/project/${encodeURIComponent(projectId ?? "")}/version`,
        {
          loaders: JSON.stringify([loader]),
          game_versions: JSON.stringify([profile.version]),
          include_changelog: "false",
        },
        signal,
      );
      return versions
        .filter((version) => version.version_type === "release")
        .sort((a, b) => b.date_published.localeCompare(a.date_published));
    },
  });
}
