import { knownPlayers, MOCK_NOW } from "../mocks/fixtures.ts";
import { DAY_MS, MINUTE_MS } from "../timing.ts";

/** Somebody on the demo's network, whether they play right now or not. */
export interface Person {
  readonly uuid: string;
  readonly name: string;
  /** One of the people in the screenshots, whom a visitor may have picked out. */
  readonly familiar: boolean;
  readonly firstSeenAt: number;
  /** When they last logged in and left, and when they feel like playing again. */
  connectedAt: number;
  leftAt: number;
  backAt: number;
  /** The proxy they play through; none while they are away. */
  proxyId: string | null;
  rankId: string;
  rankEndsAt: number | null;
}

const FIRST = [
  "Pixel",
  "Copper",
  "Nether",
  "Mossy",
  "Silver",
  "Turbo",
  "Lunar",
  "Mango",
  "Frosty",
  "Echo",
  "Quartz",
  "Sleepy",
];
const SECOND = [
  "Fox",
  "Wolf",
  "Panda",
  "Miner",
  "Otter",
  "Falcon",
  "Golem",
  "Axolotl",
  "Cookie",
  "Raven",
  "Badger",
  "Builder",
];
const ENDINGS = ["", "_", "7", "42", "99", "HD", "x", "13", "88", "23", "TV"];
const PAIRS = FIRST.length * SECOND.length;
// Coprime to the number of pairs, so neighbours in the list have nothing in common.
const STRIDE = 29;
const VIP_EVERY = 9;
const UUID_START = "5f1c2a9e-3b7d-4e8f-a1c2-";
const FIRST_NODE = 0x9d8e7f6b0000;

function madeUp(index: number): Person {
  const pair = (index * STRIDE) % PAIRS;
  const ending = ENDINGS[Math.floor(index / PAIRS)] ?? String(index);
  const vip = index % VIP_EVERY === 0;
  return {
    uuid: `${UUID_START}${(FIRST_NODE + index * STRIDE).toString(16)}`,
    name: `${FIRST[pair % FIRST.length]}${SECOND[Math.floor(pair / FIRST.length)]}${ending}`,
    firstSeenAt: MOCK_NOW - (1 + ((index * 17) % 300)) * DAY_MS,
    familiar: false,
    connectedAt: MOCK_NOW - (1 + ((index * 7) % 190)) * MINUTE_MS,
    leftAt: MOCK_NOW - (1 + ((index * 11) % 120)) * MINUTE_MS,
    backAt: MOCK_NOW,
    proxyId: null,
    rankId: vip ? "vip" : "default",
    rankEndsAt: vip ? MOCK_NOW + (2 + (index % 40)) * DAY_MS : null,
  };
}

/** As many people as asked for: those of the screenshots first, then made-up ones, always the same. */
export function crowdOf(size: number): Person[] {
  const familiar = knownPlayers.map(
    (player, index): Person => ({
      uuid: player.uuid,
      name: player.name,
      familiar: true,
      firstSeenAt: Date.parse(player.firstSeenAt),
      connectedAt: MOCK_NOW - (3 + index * 11) * MINUTE_MS,
      leftAt: Date.parse(player.lastSeenAt),
      backAt: MOCK_NOW,
      proxyId: null,
      rankId: player.permissionGroupId,
      rankEndsAt: player.rankExpiresAt
        ? Date.parse(player.rankExpiresAt)
        : null,
    }),
  );
  return [
    ...familiar,
    ...Array.from({ length: size - familiar.length }, (_, index) =>
      madeUp(index),
    ),
  ];
}
