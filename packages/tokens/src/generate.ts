import { mkdirSync, writeFileSync } from "node:fs";
import { renderCss, stylesheetUrl } from "./css.ts";
import { layout } from "./tokens.ts";

mkdirSync(new URL(".", stylesheetUrl), { recursive: true });
writeFileSync(stylesheetUrl, renderCss());

// The desktop app's Rust side reads the size its windows never go below (D-0170).
const { width, height } = layout.reviewViewports[0];
writeFileSync(
  new URL("layout.json", stylesheetUrl),
  `${JSON.stringify({ smallestWindow: { width, height } }, null, 2)}\n`,
);
