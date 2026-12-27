import type { CSSProperties } from "react";
import { box } from "./projection.ts";

interface BlockProps {
  shape: Parameters<typeof box>[0];
  className?: string;
  style?: CSSProperties;
  /** Which of three shades its upper side has. */
  shade?: number;
}

/** One block, in the colour that --block and --side name around it. */
export function Block({ shape, className, style, shade = 0 }: BlockProps) {
  const { top, left, right } = box(shape);
  return (
    <g className={className} style={style}>
      <polygon points={left} className="block-left" />
      <polygon points={right} className="block-right" />
      <polygon points={top} className={`block-top-${shade}`} />
    </g>
  );
}
