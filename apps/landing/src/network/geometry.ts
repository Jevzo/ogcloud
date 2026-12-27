/** The network's ground, in blocks: islands on a grid of three by three, all joined to the proxy's in the middle. */
export interface Point {
  x: number;
  y: number;
}

/** A block of an island on which one player can stand. */
export interface Place {
  slot: number;
  tile: number;
}

export const ISLAND_SIZE = 6;
export const TILES = ISLAND_SIZE * ISLAND_SIZE;
const GAP = 5;
const PITCH = ISLAND_SIZE + GAP;

/** The proxy's slot, through which every way leads, as every connection does. */
export const PROXY_SLOT = 0;

/** The block of the proxy's island before the portal, through which players come into the network. */
export const ENTRANCE: Place = { slot: PROXY_SLOT, tile: 14 };

/** Where the slots are, seen from the proxy's. */
const DIRECTIONS: readonly Point[] = [
  { x: 0, y: 0 },
  { x: -1, y: -1 },
  { x: 0, y: -1 },
  { x: 1, y: -1 },
  { x: 1, y: 0 },
  { x: 1, y: 1 },
  { x: 0, y: 1 },
  { x: -1, y: 1 },
  { x: -1, y: 0 },
];

function direction(slot: number): Point {
  const found = DIRECTIONS[slot];
  if (!found) throw new Error(`there is no slot ${slot}`);
  return found;
}

/** The corner of a slot's island that is farthest away. */
export function origin(slot: number): Point {
  const { x, y } = direction(slot);
  return { x: x * PITCH, y: y * PITCH };
}

export function tileCorner({ slot, tile }: Place): Point {
  const { x, y } = origin(slot);
  return {
    x: x + (tile % ISLAND_SIZE),
    y: y + Math.floor(tile / ISLAND_SIZE),
  };
}

export function standing(place: Place): Point {
  const { x, y } = tileCorner(place);
  return { x: x + 0.5, y: y + 0.5 };
}

const HALF = ISLAND_SIZE / 2;
export const PROXY_CENTRE: Point = { x: HALF, y: HALF };

/** Where the bridge to a slot leaves the proxy's island, and where it reaches the slot's. */
function gates(slot: number): [Point, Point] {
  const { x, y } = direction(slot);
  const corner = origin(slot);
  return [
    { x: HALF + x * HALF, y: HALF + y * HALF },
    { x: corner.x + HALF - x * HALF, y: corner.y + HALF - y * HALF },
  ];
}

/** The middles of the planks between the proxy's island and a slot's. */
export function planks(slot: number): Point[] {
  const [start] = gates(slot);
  const { x, y } = direction(slot);
  return Array.from({ length: GAP }, (_, index) => ({
    x: start.x + x * (index + 0.5),
    y: start.y + y * (index + 0.5),
  }));
}

/** The corners of the way from the proxy's island to a place on another one. */
export function wayFromProxy(to: Place): Point[] {
  return [...gates(to.slot), standing(to)];
}

/** The corners of the way between two places on different islands, both ends included. */
export function way(from: Place, to: Place): Point[] {
  const start = [standing(from)];
  return from.slot === PROXY_SLOT
    ? [...start, ...wayFromProxy(to)]
    : [...start, ...gates(from.slot).reverse(), ...wayFromProxy(to)];
}

export function distance(points: readonly Point[]): number {
  return points
    .slice(1)
    .reduce(
      (sum, { x, y }, index) =>
        sum +
        Math.hypot(x - (points[index]?.x ?? x), y - (points[index]?.y ?? y)),
      0,
    );
}
