import { memo, useLayoutEffect, useRef } from "react";
import {
  distance,
  type Point,
  PROXY_CENTRE,
  standing,
  way,
  wayFromProxy,
} from "../network/geometry.ts";
import type { Player } from "../network/network.ts";
import { Block } from "./block.tsx";
import { ISLAND_HEIGHT, project } from "./projection.ts";

interface FigureProps {
  player: Player;
  walking: boolean;
  /** The network's time, for a way that starts a moment later. */
  now: () => number;
  still: boolean;
}

/** The one player of the network whose name shows. */
export const THORSTEN = "TestoThorsten";

const onDrawing = (point: Point) => project(point, ISLAND_HEIGHT);
const moveTo = ({ x, y }: Point) =>
  `translate(${x.toFixed(1)}px, ${y.toFixed(1)}px)`;

/** A player, who walks to every new place over the bridges. */
export const Figure = memo(function Figure({
  player,
  walking,
  now,
  still,
}: FigureProps) {
  const group = useRef<SVGGElement>(null);
  const interruptedAt = useRef<Point | null>(null);
  const { trip, place } = player;

  useLayoutEffect(() => {
    const element = group.current;
    if (!element || !trip || still) return;
    const from = interruptedAt.current;
    const corners = from
      ? [PROXY_CENTRE, ...wayFromProxy(place)]
      : way(trip.from, place);
    const frames = walk(corners, from);
    const animation = element.animate(frames, {
      duration: trip.arrives - trip.starts,
      delay: Math.max(trip.starts - now(), 0),
      fill: "backwards",
    });
    return () => {
      // Whoever is sent elsewhere on the way turns around where they are.
      const { e, f } = new DOMMatrixReadOnly(
        getComputedStyle(element).transform,
      );
      interruptedAt.current =
        animation.playState === "finished" ? null : { x: e, y: f };
      animation.cancel();
    };
  }, [trip, place, now, still]);

  return (
    <g ref={group} style={{ transform: moveTo(onDrawing(standing(place))) }}>
      <g className={walking && !still ? "walking" : undefined}>
        <Body look={player.look} />
        {player.isThorsten && <NameTag name={THORSTEN} />}
      </g>
    </g>
  );
});

/** Keyframes along the corners of a way at one speed, from a point on the drawing if there is one. */
function walk(corners: Point[], from: Point | null): Keyframe[] {
  const total = distance(corners);
  const frames = corners.map((corner, index) => ({
    transform: moveTo(onDrawing(corner)),
    offset: distance(corners.slice(0, index + 1)) / total,
  }));
  if (!from) return frames;
  const lead = 0.2;
  return [
    { transform: moveTo(from), offset: 0 },
    ...frames.map(({ transform, offset }) => ({
      transform,
      offset: lead + offset * (1 - lead),
    })),
  ];
}

/** Legs, body, head and hair, around the point the player stands on. */
const PARTS = [
  { part: "legs", z: 0, width: 0.4, depth: 0.32, height: 0.45 },
  { part: "shirt", z: 0.45, width: 0.5, depth: 0.36, height: 0.55 },
  { part: "skin", z: 1, width: 0.46, depth: 0.46, height: 0.36 },
  { part: "hair", z: 1.36, width: 0.48, depth: 0.48, height: 0.13 },
] as const;

export const Body = memo(function Body({ look }: { look: number }) {
  return (
    <g className={`look-${look}`}>
      {PARTS.map(({ part, z, width, depth, height }) => (
        <Block
          key={part}
          className={part}
          shape={{
            x: PROXY_CENTRE.x - width / 2,
            y: PROXY_CENTRE.y - depth / 2,
            z,
            width,
            depth,
            height,
          }}
        />
      ))}
    </g>
  );
});

/** How far the game's typeface moves on for each letter at the size of a name tag, and the room around a name. */
const LETTER = 10;
const TAG_PADDING = 6;

export function NameTag({ name }: { name: string }) {
  const width = name.length * LETTER + TAG_PADDING;
  return (
    <g className={name === THORSTEN ? "name-tag name-tag-known" : "name-tag"}>
      <rect x={-width / 2} y="-58" width={width} height="22" />
      <text y="-42" textAnchor="middle">
        {name}
      </text>
    </g>
  );
}
