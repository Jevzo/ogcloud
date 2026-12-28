import { useId } from "react";
import { cn } from "../lib/cn.ts";
import { gameLook } from "./minecraft.ts";

interface PortalShapeProps {
  look: keyof typeof gameLook.portals;
  /** The rows of its record, top or north first: `#` is a block of portal. */
  rows: readonly string[];
  className?: string;
}

// The game's textures are 16 pixels a block; every pixel here is two of them, and the pattern repeats after 2 blocks.
const PIXEL = 1 / 8;
const REPEAT = 2;

/** Each run of brighter or darker pixels as [x, y, length], in the pattern's own pixels. */
const PIXELS = {
  nether: {
    light: [
      [2, 1, 3],
      [5, 2, 2],
      [12, 4, 3],
      [10, 5, 2],
      [1, 8, 2],
      [3, 9, 3],
      [6, 10, 2],
      [13, 11, 2],
      [8, 13, 3],
      [11, 14, 2],
    ],
    dark: [
      [8, 1, 3],
      [3, 4, 3],
      [6, 5, 2],
      [13, 7, 3],
      [9, 8, 2],
      [0, 11, 3],
      [3, 12, 2],
      [12, 13, 2],
      [1, 15, 3],
    ],
  },
  end: {
    light: [
      [3, 1, 1],
      [11, 2, 1],
      [7, 4, 1],
      [14, 6, 1],
      [1, 7, 1],
      [9, 9, 1],
      [4, 11, 1],
      [12, 12, 1],
      [7, 14, 1],
      [15, 15, 1],
    ],
    dark: [
      [5, 0, 4],
      [0, 3, 3],
      [10, 5, 3],
      [3, 6, 4],
      [11, 8, 4],
      [6, 12, 3],
      [0, 13, 3],
      [10, 14, 3],
    ],
  },
} as const;

/** A portal's blocks as the game colours them, as large as whatever holds it allows, which also says what it shows (D-0361). */
export function PortalShape({ look, rows, className }: PortalShapeProps) {
  const texture = useId();
  const colours = gameLook.portals[look];
  const blocks = rows
    .flatMap((row, y) =>
      [...row].map((block, x) => (block === "#" ? `M${x} ${y}h1v1h-1z` : "")),
    )
    .join("");
  return (
    <svg
      viewBox={`0 0 ${rows[0]?.length ?? 0} ${rows.length}`}
      shapeRendering="crispEdges"
      className={cn("block", className)}
      aria-hidden="true"
    >
      <pattern
        id={texture}
        width={REPEAT}
        height={REPEAT}
        patternUnits="userSpaceOnUse"
      >
        <rect width={REPEAT} height={REPEAT} fill={colours.base} />
        {(["light", "dark"] as const).flatMap((shade) =>
          PIXELS[look][shade].map(([x, y, length]) => (
            <rect
              key={`${shade} ${x} ${y}`}
              x={x * PIXEL}
              y={y * PIXEL}
              width={length * PIXEL}
              height={PIXEL}
              fill={colours[shade]}
            />
          )),
        )}
      </pattern>
      <path d={blocks} fill={`url(#${texture})`} />
    </svg>
  );
}
