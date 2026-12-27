import { Block } from "./block.tsx";
import { box, ISLAND_HEIGHT } from "./projection.ts";

const LEFT = 0.9;
const BACK = 1;
const POST = 0.5;
const OPENING = { width: 2, height: 2.3 };
export const PORTAL_DEPTH = LEFT + POST + BACK;

/** The network's way in, on the proxy's island. */
export function Portal() {
  const post = {
    y: BACK,
    z: ISLAND_HEIGHT,
    width: POST,
    depth: POST,
    height: OPENING.height,
  };
  const { left: light } = box({
    ...post,
    x: LEFT + POST,
    width: OPENING.width,
    depth: POST / 2,
  });
  return (
    <g className="portal">
      <Block shape={{ ...post, x: LEFT }} />
      <polygon className="portal-light" points={light} />
      <Block shape={{ ...post, x: LEFT + POST + OPENING.width }} />
      <Block
        shape={{
          ...post,
          x: LEFT,
          z: ISLAND_HEIGHT + OPENING.height,
          width: OPENING.width + 2 * POST,
          height: POST,
        }}
      />
    </g>
  );
}
