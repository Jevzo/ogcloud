export interface Place {
  world: string;
  x: number;
  y: number;
  z: number;
}

const DIGITS = 1;

/** Where something stands: its world, then x, y and z to a tenth of a block, as they are written into a form. */
export const placeOf = ({ world, ...at }: Place): string =>
  `${world} ${coordinatesOf(at)}`;

export const coordinatesOf = ({ x, y, z }: Omit<Place, "world">): string =>
  [x, y, z].map((n) => Number(n.toFixed(DIGITS))).join(" ");
