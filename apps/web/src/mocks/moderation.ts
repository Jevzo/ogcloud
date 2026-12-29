import type {
  ChatRuleSettings,
  ChatRuleView,
  ModerationSettingsView,
  ModeratorView,
  PlayerNoteView,
  PunishmentChoiceView,
  PunishmentStep,
  PunishmentTemplateView,
  PunishmentView,
  SecondAccountView,
} from "@ogcloud/api-client";
import { DAY_MS, HOUR_MS, iso, MINUTE_MS } from "../timing.ts";
import { knownPlayers, MOCK_NOW } from "./fixtures.ts";

// A network's punishments for the screenshots; the demo goes on from them (D-0364).

const HOUR = 3_600;
const DAY = 24 * HOUR;
const SECOND_MS = 1_000;
const MINUTES_A_DAY = DAY_MS / MINUTE_MS;

export const minutesAgo = (minutes: number) =>
  iso(MOCK_NOW - minutes * MINUTE_MS);
export const idOf = (kind: string, index: number) =>
  `0195b1d2-7c4e-7a10-9f3e-0000000${kind}${index.toString().padStart(4, "0")}`;
const lasting = (...seconds: (number | null)[]): PunishmentStep[] =>
  seconds.map((durationSeconds) => ({ durationSeconds }));

const template = (
  index: number,
  name: string,
  kind: PunishmentView["kind"],
  steps: PunishmentStep[],
  message: string | null = null,
): PunishmentTemplateView => ({
  id: idOf("e", index),
  settings: { name, kind, message, steps },
  version: 1,
});

/** The five a new network starts with (V18), and one its owner added. */
export const punishmentTemplates: PunishmentTemplateView[] = [
  template(1, "Advertising", "MUTE", lasting(7 * DAY, 30 * DAY, null)),
  template(2, "Cheating", "BAN", lasting(30 * DAY, null)),
  template(3, "Griefing", "BAN", lasting(3 * DAY, 14 * DAY, null)),
  template(4, "Insults", "MUTE", lasting(DAY, 7 * DAY, 30 * DAY)),
  template(5, "Spam", "MUTE", lasting(HOUR, DAY, 7 * DAY)),
  template(
    6,
    "Unfitting name",
    "KICK",
    [],
    "<gold><bold>That name does not fit in here</bold>\n\n<gray>Change it and come back, <white>{name}<gray>.",
  ),
];

export function recordById<T extends { id: string }>(
  records: readonly T[],
  id: unknown,
): T {
  const found = records.find((candidate) => candidate.id === id);
  if (found === undefined) throw new Error(`No fixture ${id}`);
  return found;
}

type WhatARuleNeeds = Partial<ChatRuleSettings> &
  Pick<ChatRuleSettings, "name" | "kind">;

const chatRule = (index: number, given: WhatARuleNeeds): ChatRuleView => ({
  id: idOf("3", index),
  settings: {
    enabled: true,
    words: [],
    allowedAddresses: [],
    repeatSeconds: null,
    capitalPercent: null,
    capitalLetters: null,
    punishment: null,
    ...given,
  },
  version: 1,
});
const punishedBy = (
  templateId: string,
  hits: number,
  withinMinutes: number,
) => ({
  punishment: { templateId, hits, withinMinutes },
});

/** A new network has none; these are what its owner wrote (D-0366). */
export const chatRules: ChatRuleView[] = [
  chatRule(1, {
    name: "Flooding",
    kind: "REPEATS",
    repeatSeconds: 30,
    ...punishedBy(idOf("e", 5), 5, 5),
  }),
  chatRule(2, {
    name: "Links",
    kind: "LINKS",
    allowedAddresses: ["blockhaven.example", "youtube.com"],
    ...punishedBy(idOf("e", 1), 3, 60),
  }),
  chatRule(3, {
    name: "Shouting",
    kind: "CAPITALS",
    enabled: false,
    capitalPercent: 70,
    capitalLetters: 8,
  }),
  chatRule(4, {
    name: "Swearing",
    kind: "WORDS",
    words: ["idiot*", "noob", "shut up", "trash player", "dumb*"],
    ...punishedBy(idOf("e", 4), 3, 10),
  }),
];

export const moderationSettings: ModerationSettingsView = {
  settings: {
    muteMessage:
      "<red>You cannot write: <white>{reason}\n<gray>Until <white>{until}<gray>, time left: <white>{left}",
    kickMessage: "<red>You were kicked: <white>{reason}",
    banMessage:
      "<red><bold>You are banned from this network</bold>\n\n<gray>Reason: <white>{reason}\n<gray>Until: <white>{until}\n<gray>Time left: <white>{left}\n\n<dark_gray>#{id}",
    permanentText: "permanent",
    mutedCommands: ["r", "reply", "whisper", "pm", "dm", "mail"],
    // The six a new network starts with (V20).
    reportReasons: [
      "Cheating",
      "Insults",
      "Spam",
      "Advertising",
      "Griefing",
      "Inappropriate name or skin",
    ],
  },
  version: 1,
};

export const MODERATORS = {
  mira: { actor: "user:0195b1d2-7c4e-7a10-9f3e-2b8d4c6a1e01", name: "mira" },
  jonas: { actor: `user:${idOf("d", 1)}`, name: "jonas" },
  kiwi: { actor: `player:${knownPlayers[2]?.uuid}`, name: "kiwibear" },
} satisfies Record<string, ModeratorView>;

interface Given {
  player: string | null;
  kind: PunishmentView["kind"];
  /** The template's name, or the moderator's own words. */
  reason: string;
  by: ModeratorView;
  minutes: number;
  /** In seconds; null never ends. */
  length?: number | null;
  step?: number;
  liftedBy?: ModeratorView;
  /** The number of the case it was given in. */
  forCase?: number;
}

export const FIRST_CASE = 112;
export const caseIdOf = (number: number) => idOf("8", number - FIRST_CASE);

const { mira, jonas, kiwi } = MODERATORS;
const FILTER: ModeratorView = {
  actor: "system:chat-filter",
  name: "Chat filter",
};
const GIVEN: Given[] = [
  {
    player: "Malachit",
    kind: "MUTE",
    reason: "Insults",
    by: FILTER,
    minutes: 14,
    length: DAY,
    step: 1,
    forCase: 119,
  },
  {
    player: "TestoThorsten",
    kind: "MUTE",
    reason: "Insults",
    by: kiwi,
    minutes: 95,
    length: DAY,
    step: 1,
    forCase: 116,
  },
  {
    player: "B4rt",
    kind: "KICK",
    reason: "Blocked the spawn, asked twice",
    by: mira,
    minutes: 190,
  },
  {
    player: "Grimbart",
    kind: "BAN",
    reason: "Cheating",
    by: jonas,
    minutes: 1_310,
    length: 30 * DAY,
    step: 1,
    forCase: 115,
  },
  {
    player: "frostbyte",
    kind: "MUTE",
    reason: "Spam",
    by: kiwi,
    minutes: 1_500,
    length: DAY,
    step: 2,
    liftedBy: jonas,
  },
  {
    player: "xX_Sniper_Xx",
    kind: "BAN",
    reason: "Griefing",
    by: mira,
    minutes: 2 * MINUTES_A_DAY,
    length: null,
    step: 3,
  },
  {
    player: "pixelpaul",
    kind: "MUTE",
    reason: "Advertising",
    by: kiwi,
    minutes: 5 * MINUTES_A_DAY,
    length: 7 * DAY,
    step: 1,
  },
  {
    player: "TestoThorsten",
    kind: "MUTE",
    reason: "Spam",
    by: kiwi,
    minutes: 6 * MINUTES_A_DAY,
    length: DAY,
    step: 2,
  },
  {
    player: "Lumi_",
    kind: "KICK",
    reason: "Unfitting name",
    by: jonas,
    minutes: 8 * MINUTES_A_DAY,
    step: 1,
  },
  {
    player: "TestoThorsten",
    kind: "MUTE",
    reason: "Spam",
    by: mira,
    minutes: 12 * MINUTES_A_DAY,
    length: HOUR,
    step: 1,
  },
  {
    player: "frostbyte",
    kind: "MUTE",
    reason: "Spam",
    by: kiwi,
    minutes: 15 * MINUTES_A_DAY,
    length: HOUR,
    step: 1,
  },
  {
    player: "xX_Sniper_Xx",
    kind: "BAN",
    reason: "Griefing",
    by: jonas,
    minutes: 23 * MINUTES_A_DAY,
    length: 14 * DAY,
    step: 2,
  },
  {
    player: null,
    kind: "BAN",
    reason: "Sold accounts",
    by: mira,
    minutes: 31 * MINUTES_A_DAY,
    length: null,
  },
  {
    player: "xX_Sniper_Xx",
    kind: "BAN",
    reason: "Griefing",
    by: kiwi,
    minutes: 40 * MINUTES_A_DAY,
    length: 3 * DAY,
    step: 1,
  },
];

const ERASED = "5f1c2a9e-3b7d-4e8f-a1c2-0000000000ff";
const FIRST_NUMBER = 1_035;

/** Every punishment, the newest first. */
export const punishments: PunishmentView[] = GIVEN.map((given, index) => {
  const { player, kind, reason, by, minutes, length, step } = given;
  const { liftedBy, forCase } = given;
  const issued = MOCK_NOW - minutes * MINUTE_MS;
  const endsAt = length == null ? null : issued + length * SECOND_MS;
  return {
    id: idOf("f", GIVEN.length - index),
    number: FIRST_NUMBER + GIVEN.length - index,
    playerUuid:
      knownPlayers.find(({ name }) => name === player)?.uuid ?? ERASED,
    playerName: player,
    kind,
    reason,
    templateId:
      punishmentTemplates.find(({ settings }) => settings.name === reason)
        ?.id ?? null,
    step: step ?? null,
    issuedAt: minutesAgo(minutes),
    issuedBy: by,
    endsAt: endsAt === null ? null : iso(endsAt),
    liftedAt: liftedBy === undefined ? null : iso(issued + 2 * HOUR_MS),
    liftedBy: liftedBy ?? null,
    running:
      kind !== "KICK" &&
      liftedBy === undefined &&
      (endsAt === null || endsAt > MOCK_NOW),
    caseId: forCase === undefined ? null : caseIdOf(forCase),
  };
});

export const playerNotes: PlayerNoteView[] = [
  {
    text: "Says a friend wrote the spam from this account. The hour stays.",
    by: mira,
    minutes: 12 * MINUTES_A_DAY - 20,
  },
  {
    text: "Admin on the build server, so please talk to them before a ban.",
    by: jonas,
    minutes: 90 * MINUTES_A_DAY,
  },
].map(({ text, by, minutes }, index) => ({
  id: idOf("9", index),
  playerUuid: knownPlayers[1]?.uuid ?? "",
  text,
  writtenBy: by,
  writtenAt: minutesAgo(minutes),
}));

/** Who shares an address, and when each joined from it last. */
const HOUSEHOLD = [
  { player: "frostbyte", minutes: 40 },
  { player: "xX_Sniper_Xx", minutes: 2 * MINUTES_A_DAY + 15 },
].map(({ player, minutes }) => ({
  playerUuid: knownPlayers.find(({ name }) => name === player)?.uuid ?? "",
  playerName: player,
  joinedAt: minutesAgo(minutes),
}));

/** Of a banned player everybody at their address, of another one the banned ones, as the API has it (D-0365). */
export function secondAccountsOf(
  uuid: string,
  all: readonly PunishmentView[],
): SecondAccountView[] {
  const banOf = (player: string) =>
    all.find(
      ({ playerUuid, kind, running }) =>
        playerUuid === player && kind === "BAN" && running,
    ) ?? null;
  if (HOUSEHOLD.every(({ playerUuid }) => playerUuid !== uuid)) return [];
  return HOUSEHOLD.filter(({ playerUuid }) => playerUuid !== uuid)
    .map((account) => ({ ...account, ban: banOf(account.playerUuid) }))
    .filter(({ ban }) => ban !== null || banOf(uuid) !== null);
}

/** The punishments a list asks for, as the API filters them. */
export function punishmentsBy(
  all: readonly PunishmentView[],
  query: URLSearchParams,
): PunishmentView[] {
  const name = query.get("name")?.toLowerCase();
  return all.filter(
    (punishment) =>
      (!query.has("playerUuid") ||
        punishment.playerUuid === query.get("playerUuid")) &&
      (!query.has("kind") || punishment.kind === query.get("kind")) &&
      (!query.has("running") ||
        String(punishment.running) === query.get("running")) &&
      (name === undefined ||
        punishment.playerName?.toLowerCase().startsWith(name)),
  );
}

/** What each template would give this player now: the more often they had it, the later its step (D-0364). */
export function choicesFor(
  uuid: string,
  templates: readonly PunishmentTemplateView[],
  all: readonly PunishmentView[],
): PunishmentChoiceView[] {
  return templates.map(({ id, settings: { name, kind, steps } }) => {
    const before = all.filter(
      (one) =>
        one.playerUuid === uuid && one.templateId === id && !one.liftedAt,
    );
    const step = before.length + 1;
    return {
      templateId: id,
      name,
      kind,
      step,
      durationSeconds:
        steps[Math.min(step, steps.length) - 1]?.durationSeconds ?? null,
      running: before.some(({ running }) => running),
    };
  });
}
