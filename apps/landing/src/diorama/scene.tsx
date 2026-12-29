import type { GroupId } from "../network/network.ts";
import { Block } from "./block.tsx";
import { Body, NameTag } from "./figure.tsx";
import { depth, ISLAND_HEIGHT, project } from "./projection.ts";

interface SceneProps {
  /** Whose server it is a piece of. */
  group: GroupId;
  people: readonly Person[];
}

interface Person {
  name: string;
  look: number;
  /** The block they stand on, counted from the piece's far corner. */
  x: number;
  y: number;
}

const WIDTH = 6;
const DEPTH = 3;
/** Around the point the whole network is drawn around, so half of it is on either side. */
const FAR = { x: 0, y: 1.5 };
const VIEW = "-134 -104 268 148";

const blocks = Array.from({ length: WIDTH * DEPTH }, (_, block) => ({
  x: block % WIDTH,
  y: Math.floor(block / WIDTH),
}));

/** A piece of a server with somebody on it, in the first screen's blocks. */
export function Scene({ group, people }: SceneProps) {
  return (
    <svg viewBox={VIEW} aria-hidden="true" className="scene">
      <g className={`ground-${group}`}>
        {blocks.map(({ x, y }) => (
          <Block
            key={`${x}/${y}`}
            shade={(x * 5 + y * 7) % 3}
            shape={{
              x: FAR.x + x,
              y: FAR.y + y,
              z: 0,
              width: 1,
              depth: 1,
              height: ISLAND_HEIGHT,
            }}
          />
        ))}
      </g>
      {people
        .toSorted((a, b) => depth(a) - depth(b))
        .map(({ name, look, x, y }) => {
          const feet = project(
            { x: FAR.x + x + 0.5, y: FAR.y + y + 0.5 },
            ISLAND_HEIGHT,
          );
          return (
            <g key={name} transform={`translate(${feet.x} ${feet.y})`}>
              <Body look={look} />
              <NameTag name={name} />
            </g>
          );
        })}
    </svg>
  );
}
