/** Figures drawn here in place of the players' skins, since the demo asks no other site for pictures (D-0235). */

const HAIR = ["#3b2a1e", "#6b4326", "#a8743a", "#d9b25f", "#8c8f94", "#7a2f2a"];
const SKIN = ["#f0c9a4", "#d9a377", "#a8704a", "#7a4c31"];
const SHIRT = [
  "#2f3e73",
  "#009399",
  "#bd5833",
  "#8e3a6e",
  "#e0a12b",
  "#37733a",
];
const TROUSERS = ["#2b3350", "#4d493f", "#3a2a4a", "#24433f"];
const EYES = "#ffffff";
const PUPILS = "#2b3350";

/** A front of 8 by 8 pixels: hair, skin, whites, pupils and a mouth. */
const FACE = [
  "hhhhhhhh",
  "hhhhhhhh",
  "hssssssh",
  "ssssssss",
  "swpsspws",
  "ssssssss",
  "sshhhhss",
  "ssssssss",
];

interface Look {
  readonly hair: string;
  readonly skin: string;
  readonly shirt: string;
  readonly trousers: string;
}

function lookOf(uuid: string): Look {
  // The ids of the demo's people differ at their end.
  const seed = Number.parseInt(uuid.replaceAll("-", "").slice(-6), 16);
  const pick = (from: readonly string[], stride: number) =>
    from[Math.floor(seed / stride) % from.length] ?? "#000000";
  return {
    hair: pick(HAIR, 1),
    skin: pick(SKIN, 3),
    shirt: pick(SHIRT, 1),
    trousers: pick(TROUSERS, 5),
  };
}

function pixels(look: Look): { colour: string; x: number; y: number }[] {
  const colours: Record<string, string> = {
    h: look.hair,
    s: look.skin,
    w: EYES,
    p: PUPILS,
  };
  return FACE.flatMap((row, y) =>
    [...row].map((key, x) => ({ colour: colours[key] ?? look.skin, x, y })),
  );
}

export const asImage = (
  viewBox: string,
  shapes: string,
  [width, height]: readonly [width?: number, height?: number] = [],
) =>
  `data:image/svg+xml,${encodeURIComponent(
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="${viewBox}"${width === undefined ? "" : ` width="${width}" height="${height}"`} shape-rendering="crispEdges">${shapes}</svg>`,
  )}`;

function head(look: Look): string {
  return asImage(
    "0 0 8 8",
    pixels(look)
      .map(
        ({ colour, x, y }) =>
          `<rect x="${x}" y="${y}" width="1" height="1" fill="${colour}"/>`,
      )
      .join(""),
  );
}

type Point = readonly [x: number, y: number, z: number];

const COS = Math.cos(Math.PI / 6);
const project = ([x, y, z]: Point) =>
  `${((x - z) * COS).toFixed(2)},${((x + z) / 2 - y).toFixed(2)}`;

/** A face of a block, darkened by how it stands to the light. */
const side = (colour: string, shade: number, corners: readonly Point[]) => {
  const points = corners.map(project).join(" ");
  const shadow = `<polygon points="${points}" fill="#000000" opacity="${shade}"/>`;
  return `<polygon points="${points}" fill="${colour}"/>${shade === 0 ? "" : shadow}`;
};

/** The two sides and the top one sees of a block, from its corner nearest to the ground and farthest away. */
function block(
  [x, y, z]: Point,
  [w, h, d]: Point,
  colour: string,
  top = colour,
): string {
  const [X, Y, Z] = [x + w, y + h, z + d];
  return [
    side(top, 0, [
      [x, Y, z],
      [X, Y, z],
      [X, Y, Z],
      [x, Y, Z],
    ]),
    side(colour, 0.12, [
      [x, y, Z],
      [X, y, Z],
      [X, Y, Z],
      [x, Y, Z],
    ]),
    side(colour, 0.32, [
      [X, y, z],
      [X, y, Z],
      [X, Y, Z],
      [X, Y, z],
    ]),
  ].join("");
}

function body(look: Look): string {
  const front = 8;
  const face = pixels(look).map(({ colour, x, y }) => {
    const [left, up] = [4 + x, 32 - y];
    return side(colour, 0.12, [
      [left, up, front],
      [left + 1, up, front],
      [left + 1, up - 1, front],
      [left, up - 1, front],
    ]);
  });
  // Back to front, as nothing here knows what hides what.
  const shapes = [
    block([4, 0, 2], [4, 12, 4], look.trousers),
    block([8, 0, 2], [4, 12, 4], look.trousers),
    block([0, 12, 2], [4, 12, 4], look.skin, look.shirt),
    block([4, 12, 2], [8, 12, 4], look.shirt),
    block([12, 12, 2], [4, 12, 4], look.skin, look.shirt),
    block([4, 24, 0], [8, 8, front], look.hair),
    ...face,
  ];
  return asImage("-9 -33 24 48", shapes.join(""));
}

export function drawnSkin(kind: "avatar" | "body", uuid: string): string {
  const look = lookOf(uuid);
  return kind === "avatar" ? head(look) : body(look);
}
