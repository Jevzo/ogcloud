import { HttpResponse, http } from "msw";
import type { ModrinthPack, ModrinthRelease } from "../modrinth.ts";

const API = "https://api.modrinth.com/v2";

const pack = (
  project_id: string,
  title: string,
  description: string,
  downloads: number,
): ModrinthPack => ({
  project_id,
  title,
  description,
  downloads,
  server_side: "required",
});

const PACKS: readonly ModrinthPack[] = [
  pack(
    "p1",
    "Vanilla Polished",
    "Vanilla as you remember it, with the rough edges sanded off",
    2_840_000,
  ),
  pack(
    "p2",
    "Couch Edition",
    "Brings the look and feel of the console editions to Java",
    1_120_000,
  ),
  pack(
    "p3",
    "Quick Step",
    "Performance mods only, for servers and players alike",
    913_000,
  ),
  pack(
    "p4",
    "Hearthside",
    "Slow, cosy survival with farming, cooking and seasons",
    88_400,
  ),
  pack(
    "p5",
    "Deep Dungeons",
    "Dungeons, bosses and loot for small groups",
    412,
  ),
];

const RELEASES: readonly ModrinthRelease[] = [
  {
    id: "v2",
    version_number: "4.1.0+26.3",
    version_type: "release",
    date_published: "2026-11-02T09:00:00Z",
  },
  {
    id: "v1",
    version_number: "4.0.2+26.3",
    version_type: "release",
    date_published: "2026-10-14T09:00:00Z",
  },
];

/** The name of the pack a release belongs to. */
export const packNameOf = (releaseId: string): string =>
  PACKS.find(({ project_id }) => releaseId.startsWith(`${project_id}-`))
    ?.title ?? "The pack";

/** Modrinth as the pack picker reads it (D-0268): a few packs, each with two releases. */
export const modrinthHandlers = [
  http.get(`${API}/search`, ({ request }) => {
    const query =
      new URL(request.url).searchParams.get("query")?.toLowerCase() ?? "";
    return HttpResponse.json({
      hits: PACKS.filter(({ title }) => title.toLowerCase().includes(query)),
    });
  }),
  http.get(`${API}/project/:id/version`, ({ params: { id } }) =>
    HttpResponse.json(
      RELEASES.map((release) => ({
        ...release,
        id: `${String(id)}-${release.id}`,
      })),
    ),
  ),
];
