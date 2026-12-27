import type { Point } from "../network/geometry.ts";
import { PROXY_CENTRE } from "../network/geometry.ts";

/** Half a block's width and depth on the drawing, and its height. */
const HALF_WIDTH = 18;
const HALF_DEPTH = 9;
const HEIGHT = 18;

export const ISLAND_HEIGHT = 1.6;
/** Planks lie a little lower than the islands they join. */
export const PLANK_HEIGHT = 1.35;

/** The part of the drawing that shows, with room above the farthest island for its players and its name. */
export const VIEW = { left: -524, top: -352, width: 1048, height: 632 };

/** Where a point of the ground, lifted by some blocks, is on the drawing; the proxy's island is around 0, 0. */
export function project({ x, y }: Point, height = 0): Point {
  const east = x - PROXY_CENTRE.x;
  const south = y - PROXY_CENTRE.y;
  return {
    x: (east - south) * HALF_WIDTH,
    y: (east + south) * HALF_DEPTH - height * HEIGHT,
  };
}

/** What stands farther south hides what is behind it. */
export const depth = ({ x, y }: Point) => x + y;

interface Box extends Point {
  /** Its lowest point. */
  z: number;
  width: number;
  depth: number;
  height: number;
}

const polygon = (corners: Point[]) =>
  corners.map(({ x, y }) => `${x.toFixed(1)},${y.toFixed(1)}`).join(" ");

/** The three sides of a box one can see, as the points of polygons. */
export function box({ x, y, z, width, depth, height }: Box) {
  const top = z + height;
  const west = { x, y: y + depth };
  const east = { x: x + width, y };
  const south = { x: x + width, y: y + depth };
  return {
    top: polygon([
      project({ x, y }, top),
      project(east, top),
      project(south, top),
      project(west, top),
    ]),
    left: polygon([
      project(west, top),
      project(south, top),
      project(south, z),
      project(west, z),
    ]),
    right: polygon([
      project(east, top),
      project(south, top),
      project(south, z),
      project(east, z),
    ]),
  };
}
