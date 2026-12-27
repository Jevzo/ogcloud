import { type CSSProperties, memo } from "react";
import {
  ISLAND_SIZE,
  origin,
  PROXY_SLOT,
  planks,
  TILES,
  tileCorner,
} from "../network/geometry.ts";
import type { GroupId } from "../network/network.ts";
import type { ServerState } from "../network/scaling.ts";
import { Block } from "./block.tsx";
import { box, ISLAND_HEIGHT, PLANK_HEIGHT } from "./projection.ts";

interface IslandProps {
  slot: number;
  kind: GroupId | "proxy";
  state: ServerState;
}

const tiles = Array.from({ length: TILES }, (_, tile) => tile);
/** Scattered, but the same on every island and at every drawing. */
const scattered = (tile: number, of: number) =>
  ((tile * tile * 7 + tile * 13 + 5) % 101) % of;

/** A server as an island of blocks, with its bridge to the proxy's. */
export const Island = memo(function Island({ slot, kind, state }: IslandProps) {
  return (
    <g className={`ground-${kind}`} data-state={state}>
      {slot !== PROXY_SLOT && <Bridge slot={slot} />}
      <g className="island">
        <Shadow slot={slot} />
        {state === "running" ? <Whole slot={slot} /> : <Loose slot={slot} />}
        {state === "starting" && <Outline slot={slot} />}
      </g>
    </g>
  );
});

function Whole({ slot }: { slot: number }) {
  const corner = origin(slot);
  const { left, right } = box({
    ...corner,
    z: 0,
    width: ISLAND_SIZE,
    depth: ISLAND_SIZE,
    height: ISLAND_HEIGHT,
  });
  return (
    <>
      <polygon points={left} className="block-left" />
      <polygon points={right} className="block-right" />
      {tiles.map((tile) => (
        <polygon
          key={tile}
          points={column(slot, tile).top}
          className={`block-top-${scattered(tile, 3)}`}
        />
      ))}
    </>
  );
}

const shape = (slot: number, tile: number) => ({
  ...tileCorner({ slot, tile }),
  z: 0,
  width: 1,
  depth: 1,
  height: ISLAND_HEIGHT,
});
const column = (slot: number, tile: number) => box(shape(slot, tile));

/** An island in single blocks, while it is built, taken down or falls apart. */
function Loose({ slot }: { slot: number }) {
  return tiles.map((tile) => (
    <Block
      key={tile}
      shape={shape(slot, tile)}
      shade={scattered(tile, 3)}
      className="loose"
      style={
        {
          "--order": tile / TILES,
          "--chance": scattered(tile, 101) / 101,
          "--drift": `${scattered(tile, 11) * 6 - 30}px`,
        } as CSSProperties
      }
    />
  ));
}

/** Where a starting server will stand. */
function Outline({ slot }: { slot: number }) {
  const { top, left, right } = box({
    ...origin(slot),
    z: 0,
    width: ISLAND_SIZE,
    depth: ISLAND_SIZE,
    height: ISLAND_HEIGHT,
  });
  return (
    <g className="blueprint">
      <polygon points={left} />
      <polygon points={right} />
      <polygon points={top} />
    </g>
  );
}

function Shadow({ slot }: { slot: number }) {
  const { x, y } = origin(slot);
  const { top } = box({
    x: x - 0.4,
    y: y + 0.6,
    z: -0.6,
    width: ISLAND_SIZE + 0.4,
    depth: ISLAND_SIZE + 0.4,
    height: 0,
  });
  return <polygon points={top} className="island-shadow" />;
}

function Bridge({ slot }: { slot: number }) {
  const width = 0.76;
  return (
    <g className="ground-bridge bridge">
      {planks(slot).map(({ x, y }) => (
        <Block
          key={`${x}/${y}`}
          shape={{
            x: x - width / 2,
            y: y - width / 2,
            z: PLANK_HEIGHT - 0.35,
            width,
            depth: width,
            height: 0.35,
          }}
        />
      ))}
    </g>
  );
}
