import { mkdirSync, writeFileSync } from "node:fs";
import { stylesheets, stylesheetUrl } from "./css.ts";
import { layout } from "./tokens.ts";

mkdirSync(stylesheetUrl("."), { recursive: true });
for (const [name, render] of Object.entries(stylesheets)) {
  writeFileSync(stylesheetUrl(name), render());
}

// The desktop app's Rust side reads the size its windows never go below (D-0170).
const { width, height } = layout.reviewViewports[0];
writeFileSync(
  stylesheetUrl("layout.json"),
  `${JSON.stringify({ smallestWindow: { width, height } }, null, 2)}\n`,
);
