import {
  containers,
  fonts,
  fontWeights,
  motion,
  namedSpacings,
  radius,
  themes,
  typeScale,
} from "./tokens.ts";

/** surface2 -> surface-2, accentSoft -> accent-soft: the names CSS variables and Tailwind utilities use. */
export const kebab = (name: string) =>
  name.replace(/([a-z])([A-Z0-9])/g, "$1-$2").toLowerCase();

/** Spacings that follow the density's sizes: the variable `--og-<name>-height` behind each. */
export const sizedSpacings = ["row", "control", "nav-item"] as const;

/** The utility names each Tailwind theme namespace holds, e.g. `bg-surface-2`, `text-title`, `rounded-card`. */
export const utilityNames = {
  colour: Object.keys(themes.light.colours).map(kebab),
  shadow: Object.keys(themes.light.shadows),
  radius: Object.keys(radius),
  text: [...Object.keys(typeScale).map(kebab), "table"],
  fontWeight: Object.keys(fontWeights),
  font: Object.keys(fonts),
  ease: Object.keys(motion.easing),
  container: Object.keys(containers).map(kebab),
  spacing: [...sizedSpacings, ...Object.keys(namedSpacings).map(kebab)],
} as const;
