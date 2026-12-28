import type { TOCItemType } from "fumadocs-core/toc";
import type { Document, HttpMethods, OperationItem } from "fumadocs-openapi";
import { once } from "../once.ts";

export const loadContract = once(async () => {
  const { default: contract } = await import("virtual:api-contract");
  return contract;
});

/** A page of the reference: one area of the contract, by the name the contract gives it. */
interface Area {
  name: string;
  file: string;
  description: string;
}

/** In the order of the sidebar. */
export const areas: Area[] = [
  {
    name: "Overview",
    file: "overview",
    description: "The network at a glance, its last 24 hours, and the search.",
  },
  {
    name: "Servers",
    file: "servers",
    description:
      "Start and stop servers, move their players, and run console commands.",
  },
  {
    name: "Groups",
    file: "groups",
    description: "Make, change, restart and delete groups.",
  },
  {
    name: "Templates",
    file: "templates",
    description:
      "Upload, import, activate and download what a group's servers start with.",
  },
  {
    name: "Players",
    file: "players",
    description: "See players, move them, and give them ranks.",
  },
  {
    name: "Moderation",
    file: "moderation",
    description:
      "Work on reports, mute, kick and ban players, and change the settings for both.",
  },
  {
    name: "Permission groups",
    file: "permission-groups",
    description: "The ranks and what they allow in game.",
  },
  {
    name: "NPCs",
    file: "npcs",
    description: "The figures that send players on to a group.",
  },
  {
    name: "Portals",
    file: "portals",
    description:
      "The portals that send players on to a group. New ones are painted in game.",
  },
  {
    name: "Network",
    file: "network",
    description:
      "The network's settings, its maintenance, and restarts of everything.",
  },
  {
    name: "Texts",
    file: "texts",
    description: "Check an in-game text and see how it looks.",
  },
  {
    name: "Activity",
    file: "activity",
    description: "What happened, who did it, and what is still running.",
  },
  {
    name: "Events",
    file: "events",
    description: "Hear at once what happens, without asking again and again.",
  },
  {
    name: "Users",
    file: "users",
    description: "The people who may sign in to the dashboard.",
  },
  {
    name: "Roles",
    file: "roles",
    description: "What the dashboard's users may do.",
  },
  {
    name: "OAuth clients",
    file: "oauth-clients",
    description: "The scripts and bots that may use the API.",
  },
  {
    name: "Privacy",
    file: "privacy",
    description: "Export and erase what is stored about somebody.",
  },
];

/** Areas no script can use, since they are about whoever is signed in. */
const leftOut = ["Own account", "Sign-in pages"];

const methods = [
  "get",
  "post",
  "put",
  "patch",
  "delete",
] as const satisfies HttpMethods[];

/** Of a call's heading, as the search knows it. */
export const anchor = (title: string) =>
  title
    .toLowerCase()
    .replaceAll(/[^\w\s-]/g, "")
    .replaceAll(" ", "-");

export interface ApiPage extends Area {
  operations: OperationItem[];
  toc: TOCItemType[];
}

/** By address, but first what most of an area's calls are about, as `/servers` before `/commands`. */
function pathsInOrder(contract: Document): string[] {
  const subject = (path: string) => path.split("/")[3];
  const paths = Object.keys(contract.paths ?? {}).sort();
  const calls = Map.groupBy(paths, subject);
  const weight = (path: string) => calls.get(subject(path))?.length ?? 0;
  return paths.sort((a, b) => weight(b) - weight(a));
}

/**
 * The reference's pages: every call a script can make. An area that has no page here and is not left out on purpose fails
 * the build, and so do two calls by one name.
 */
export function apiPages(contract: Document): ApiPage[] {
  const pages = new Map(
    areas.map((area): [string, ApiPage] => [
      area.name,
      { ...area, operations: [], toc: [] },
    ]),
  );
  for (const path of pathsInOrder(contract))
    for (const method of methods) {
      const operation = contract.paths?.[path]?.[method];
      if (!operation) continue;
      const { tags = [], summary: title } = operation;
      const [area = ""] = tags;
      if (leftOut.includes(area) || "x-owners-only" in operation) continue;
      const page = pages.get(area);
      const url = `#${anchor(title ?? "")}`;
      if (!page || !title || page.toc.some((call) => call.url === url))
        throw new Error(
          `no page or no name of its own for ${method} ${path} (${area})`,
        );
      page.operations.push({ path, method });
      page.toc.push({ title, url, depth: 2 });
    }
  return [...pages.values()];
}
