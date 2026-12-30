import { asImage } from "./skins.ts";

/** What players' screenshots show in the demo and the mocks, drawn here a block at a time. */

const COLOURS: Record<string, string> = {
  s: "#8fb6e8",
  c: "#eef3fa",
  g: "#6c9a3f",
  d: "#7a5636",
  t: "#8c8f94",
  w: "#a8743a",
  l: "#4d7a34",
  r: "#b3204a",
  b: "#2f3e73",
  k: "#f0c9a4",
  h: "#3b2a1e",
};

/** A bridge somebody took the middle out of, and one of them still standing there. */
const BRIDGE = [
  "ssssssssssssssssssssssss",
  "sssccccssssssssssssssssss",
  "ssccccccssssssssscccssss",
  "ssssssssssssssssccccccss",
  "ssssssssssssssssssssssss",
  "sllllsssssssssssssssssss",
  "sllllssssssssssshhssssss",
  "slllllsssssssssskkssssss",
  "ssswwsssssssssssrrssssss",
  "ssswwsssssssssssbbssssss",
  "ggggggwwwwwsssswwwwggggg",
  "ddddddddsssssssssddddddd",
  "dddttdddsssssssssdddttdd",
  "ttttttdssssssssssstttttt",
];

/** A house in flames. */
const FIRE = [
  "ssssssssssssssssssssssss",
  "ssssssssssrsssssssssssss",
  "sccccssssrrrssssssssssss",
  "ccccccssrwrrwsssssscccss",
  "sssssssrwwwwwwssssccccss",
  "ssssssrwwwrwwwwsssssssss",
  "sssssswwwwrrwwwsssssssss",
  "ssssssttttttttttssssssss",
  "sshhssttccttcctssssssllls",
  "sskksstrccttcctsssssslll",
  "ssbbssttttwwtttsssssssws",
  "ssttssttttwwtttsssssssws",
  "gggggggggggggggggggggggg",
  "dddddddddddddttddddddddd",
];

/** One as wide as a screen, one held upright; as large as such pictures are, so there is something to look closer at. */
const WIDE = {
  blocks: BRIDGE,
  view: "0 0 24 13.5",
  size: [1_920, 1_080],
} as const;
const SCENES = [
  WIDE,
  { blocks: FIRE, view: "6 1 10 13", size: [1_000, 1_300] },
] as const;

/** One of the scenes, always the same for the same file. */
export function drawnScreenshot(id: string): string {
  const seed = Number.parseInt(id.slice(-2), 16);
  // Halved, since a video stands between the two pictures of the mocks.
  const scene = SCENES[Math.floor(seed / 2) % SCENES.length] ?? WIDE;
  const blocks = scene.blocks.flatMap((row, y) =>
    [...row].map(
      (key, x) =>
        `<rect x="${x}" y="${y}" width="1" height="1" fill="${COLOURS[key]}"/>`,
    ),
  );
  return asImage(scene.view, blocks.join(""), scene.size);
}
