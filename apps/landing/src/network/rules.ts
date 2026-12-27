import type { GroupId, Rules } from "./network.ts";

const TREES = [0, 10, 25];

/** The network on a screen with room for all nine islands. */
export const WIDE: Rules = {
  scaling: {
    lobby: {
      fewest: 2,
      most: 3,
      playersPerServer: 24,
      startAbove: 0.5,
      stopBelow: 0.25,
    },
    bedwars: {
      fewest: 1,
      most: 4,
      playersPerServer: 16,
      startAbove: 0.8,
      stopBelow: 0.3,
    },
    survival: {
      fewest: 1,
      most: 1,
      playersPerServer: 30,
      startAbove: 1,
      stopBelow: 0,
    },
  },
  slots: { lobby: [1, 2, 3], bedwars: [4, 5, 6, 7], survival: [8] },
  blocked: { lobby: [], bedwars: [], survival: TREES },
  wander: true,
};

/** The network on a phone, which does not show the slots at the far left and right. */
export const NARROW: Rules = {
  ...WIDE,
  scaling: {
    ...WIDE.scaling,
    lobby: { ...WIDE.scaling.lobby, most: 2 },
    bedwars: { ...WIDE.scaling.bedwars, most: 3 },
  },
  slots: { lobby: [1, 2], bedwars: [4, 5, 6], survival: [8] },
};

/** Who is there when the page opens, how many come by themselves, and the most the slider takes. */
export const OPENING = {
  players: 26,
  servers: { lobby: 2, bedwars: 1, survival: 1 } satisfies Record<
    GroupId,
    number
  >,
};
export const CROWD = {
  wide: { evening: 71, most: 120 },
  narrow: { evening: 48, most: 72 },
};
