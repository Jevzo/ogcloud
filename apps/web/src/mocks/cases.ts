import type {
  AssigneeView,
  CaseChatLineView,
  CaseDetailsView,
  CaseFileView,
  CaseReportView,
  CaseView,
  ModeratorView,
} from "@ogcloud/api-client";
import { DAY_MS, MINUTE_MS } from "../timing.ts";
import { knownPlayers, servers } from "./fixtures.ts";
import {
  caseIdOf,
  FIRST_CASE,
  idOf,
  MODERATORS,
  minutesAgo,
} from "./moderation.ts";

// What players reported each other for, for the screenshots; the demo goes on from it (D-0363).

const { mira, jonas, kiwi } = MODERATORS;
const MINUTES_A_DAY = DAY_MS / MINUTE_MS;
const MEBIBYTE = 1_024 * 1_024;

const uuidOf = (name: string) => {
  const found = knownPlayers.find((player) => player.name === name);
  if (found === undefined) throw new Error(`No fixture player ${name}`);
  return found.uuid;
};
const serverNames = (group: string) =>
  servers
    .filter(({ groupId, state }) => groupId === group && state === "RUNNING")
    .map(({ displayName }) => displayName);
const [LOBBY = "", OTHER_LOBBY = ""] = serverNames("lobby");
const [BEDWARS = ""] = serverNames("bedwars");

interface Told {
  minutes: number;
  /** Nobody for a plugin, and for the chat filter, which quotes what it held back. */
  by: string | null;
  reason: string;
  heldBack?: string;
  plugin?: string;
}
interface Said {
  minutes: number;
  by: string;
  text: string;
  to?: string;
  on?: string;
}
interface Given {
  player: string;
  reports: Told[];
  chat?: Said[];
  comments?: { minutes: number; by: ModeratorView; text: string }[];
  files?: {
    minutes: number;
    by: ModeratorView;
    name: string;
    type: CaseFileView["type"];
    sizeBytes: number;
  }[];
  holder?: { who: ModeratorView; minutes: number };
  closed?: {
    by: ModeratorView;
    minutes: number;
    outcome: NonNullable<CaseView["outcome"]>;
  };
}

const JOIN = "JOIN MY TEAM";
const GIVEN: Given[] = [
  {
    player: "B4rt",
    reports: [{ minutes: 3, by: "Nachtfalke", reason: "Griefing" }],
    chat: [
      { minutes: 6, by: "B4rt", text: "looks better without the bridge" },
      { minutes: 5.4, by: "Nachtfalke", text: "that was my bridge" },
      { minutes: 5, by: "B4rt", text: "was" },
    ],
  },
  {
    player: "frostbyte",
    reports: [
      { minutes: 11, by: "TestoThorsten", reason: "Spam" },
      { minutes: 10, by: "redstoneRita", reason: "Insults" },
      { minutes: 8, by: "sunny_side", reason: "Spam" },
    ],
    chat: [
      {
        minutes: 16.6,
        by: "TestoThorsten",
        text: "one more for bedwars, who is in?",
      },
      { minutes: 16.2, by: "frostbyte", text: JOIN },
      { minutes: 16.1, by: "frostbyte", text: JOIN },
      { minutes: 16, by: "frostbyte", text: `${JOIN} ${JOIN}` },
      {
        minutes: 15.4,
        by: "redstoneRita",
        text: "frost, we read it the first time",
      },
      { minutes: 14.9, by: "frostbyte", text: "nobody asked you rita" },
      { minutes: 14.1, by: "Lumi_", text: "can you two do that elsewhere" },
      { minutes: 13.2, by: "frostbyte", text: `${JOIN} OR STAY BAD` },
      { minutes: 12.1, by: "TestoThorsten", text: "that is it, reported" },
      {
        minutes: 10.6,
        by: "frostbyte",
        to: "redstoneRita",
        text: "go cry to your mods, you are all so bad at this game",
      },
      { minutes: 9.2, by: "frostbyte", text: JOIN, on: OTHER_LOBBY },
      { minutes: 8.7, by: "sunny_side", text: "not here too", on: OTHER_LOBBY },
    ],
    comments: [
      {
        minutes: 4,
        by: jonas,
        text: "Second time this month, and the first mute was lifted. I would not lift this one.",
      },
    ],
    files: [
      {
        minutes: 5,
        by: mira,
        name: "2026-11-12_14.02.33.png",
        type: "PNG",
        sizeBytes: 1_840_212,
      },
      {
        minutes: 4.5,
        by: jonas,
        name: "what he does at the bridge.mp4",
        type: "MP4",
        sizeBytes: 48_310_772,
      },
      {
        minutes: 4,
        by: jonas,
        name: "2026-11-12_14.03.10.png",
        type: "PNG",
        sizeBytes: 2_104_518,
      },
    ],
    holder: { who: mira, minutes: 6 },
  },
  {
    player: "Malachit",
    reports: [
      {
        minutes: 14,
        by: null,
        reason: "Swearing",
        heldBack: "Testo you are an idi0t",
      },
    ],
    chat: [
      { minutes: 17, by: "Malachit", text: "who took my horse" },
      {
        minutes: 16.4,
        by: "TestoThorsten",
        text: "the horse was made of dirt",
      },
      { minutes: 14.1, by: "Malachit", text: "Testo you are an idi0t" },
    ],
  },
  {
    player: "TestoThorsten",
    reports: [
      {
        minutes: 25.2,
        by: null,
        plugin: "bedwars",
        reason: "Reach over 4 blocks",
      },
      { minutes: 24, by: "creeperKarl", reason: "Cheating" },
    ],
    chat: [
      {
        minutes: 27,
        by: "creeperKarl",
        text: "nobody hits that often",
        on: BEDWARS,
      },
      {
        minutes: 26.4,
        by: "TestoThorsten",
        text: "I do. Testo does.",
        on: BEDWARS,
      },
    ],
  },
  {
    player: "Lumi_",
    reports: [
      { minutes: 52, by: "jules", reason: "Inappropriate name or skin" },
    ],
    holder: { who: jonas, minutes: 40 },
  },
  {
    player: "TestoThorsten",
    reports: [
      { minutes: 104, by: "Malachit", reason: "Insults" },
      { minutes: 101, by: "tinyturtle", reason: "Insults" },
    ],
    closed: { by: kiwi, minutes: 95, outcome: "PUNISHED" },
  },
  {
    player: "Grimbart",
    reports: [
      { minutes: 1_340, by: "Orbital", reason: "Cheating" },
      { minutes: 1_336, by: "jules", reason: "Cheating" },
      { minutes: 1_331, by: "B4rt", reason: "Cheating" },
      { minutes: 1_322, by: "pixelpaul", reason: "Cheating" },
    ],
    closed: { by: jonas, minutes: 1_310, outcome: "PUNISHED" },
  },
  {
    player: "zoe_builds",
    reports: [
      { minutes: MINUTES_A_DAY + 240, by: "Grimbart", reason: "Cheating" },
    ],
    closed: { by: mira, minutes: MINUTES_A_DAY, outcome: "NOTHING_FOUND" },
  },
  {
    player: "Hexenmeister",
    reports: [
      { minutes: 3 * MINUTES_A_DAY, by: "MossyStone", reason: "Advertising" },
    ],
    closed: { by: kiwi, minutes: 3 * MINUTES_A_DAY - 9, outcome: "HANDLED" },
  },
];

function detailsOf(given: Given, index: number): CaseDetailsView {
  const { player, holder, closed } = given;
  const place = GIVEN.length - index;
  const reports: CaseReportView[] = given.reports.map(
    ({ by, reason, minutes, heldBack = null, plugin = null }, report) => ({
      id: idOf("7", place * 100 + report),
      reporterUuid: by === null ? null : uuidOf(by),
      reporterName: by,
      reason,
      heldBack,
      pluginGroup: plugin,
      reportedAt: minutesAgo(minutes),
    }),
  );
  const chat: CaseChatLineView[] = (given.chat ?? []).map(
    ({ minutes, by, text, to, on }, line) => ({
      id: idOf("6", place * 100 + line),
      serverName: on ?? LOBBY,
      playerUuid: uuidOf(by),
      playerName: by,
      recipientName: to ?? null,
      text,
      saidAt: minutesAgo(minutes),
    }),
  );
  return {
    case: {
      id: caseIdOf(FIRST_CASE + place),
      number: FIRST_CASE + place,
      playerUuid: uuidOf(player),
      playerName: player,
      state:
        closed !== undefined
          ? "CLOSED"
          : holder === undefined
            ? "OPEN"
            : "TAKEN",
      reports: reports.length,
      reasons: [...new Set(reports.map(({ reason }) => reason))],
      openedAt: reports[0]?.reportedAt ?? minutesAgo(0),
      holder: holder?.who ?? null,
      mine: holder?.who === mira,
      takenAt: holder === undefined ? null : minutesAgo(holder.minutes),
      closedAt: closed === undefined ? null : minutesAgo(closed.minutes),
      closedBy: closed?.by ?? null,
      outcome: closed?.outcome ?? null,
    },
    reports,
    chat,
    chatPending: false,
    files: (given.files ?? []).map(({ minutes, by, ...file }, at) => ({
      ...file,
      id: idOf("4", place * 100 + at),
      addedBy: by,
      addedAt: minutesAgo(minutes),
    })),
    fileLimits: { maxSizeBytes: 500 * MEBIBYTE, maxFiles: 20 },
    comments: (given.comments ?? []).map(({ minutes, by, text }, comment) => ({
      id: idOf("5", place * 100 + comment),
      text,
      writtenBy: by,
      writtenAt: minutesAgo(minutes),
    })),
  };
}

/** Every case in full, the newest first. */
export const cases: CaseDetailsView[] = GIVEN.map(detailsOf);

export function caseById(id: string): CaseDetailsView {
  const found = cases.find((details) => details.case.id === id) ?? cases[0];
  if (found === undefined) throw new Error("The case fixture is empty");
  return found;
}

export const caseAssignees: AssigneeView[] = [
  { who: jonas, around: true },
  { who: kiwi, around: true },
  { who: mira, around: true },
];

/** The cases a list asks for, as the API filters them. */
export function casesBy(
  all: readonly CaseDetailsView[],
  query: URLSearchParams,
): CaseView[] {
  const states = query.getAll("state");
  const name = query.get("name")?.toLowerCase();
  return all
    .map((details) => details.case)
    .filter(
      (view) =>
        (states.length === 0 || states.includes(view.state)) &&
        (!query.has("playerUuid") ||
          view.playerUuid === query.get("playerUuid")) &&
        (query.get("mine") !== "true" || view.mine) &&
        (name === undefined || view.playerName.toLowerCase().startsWith(name)),
    );
}

export const countsOf = (all: readonly CaseDetailsView[]) => ({
  open: all.filter((details) => details.case.state === "OPEN").length,
});
