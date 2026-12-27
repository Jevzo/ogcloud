import { type Place, tileCorner } from "../network/geometry.ts";
import { Block } from "./block.tsx";
import { ISLAND_HEIGHT } from "./projection.ts";

export function Tree(place: Place) {
  const { x, y } = tileCorner(place);
  const trunk = 1.1;
  return (
    <>
      <Block
        className="trunk"
        shape={{
          x: x + 0.35,
          y: y + 0.35,
          z: ISLAND_HEIGHT,
          width: 0.3,
          depth: 0.3,
          height: trunk,
        }}
      />
      <Block
        className="leaves"
        shape={{
          x: x - 0.1,
          y: y - 0.1,
          z: ISLAND_HEIGHT + trunk,
          width: 1.2,
          depth: 1.2,
          height: 1.1,
        }}
      />
    </>
  );
}
