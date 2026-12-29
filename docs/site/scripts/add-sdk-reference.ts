import { appendFileSync, cpSync, readFileSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { sdkReference } from "../src/site.ts";

/**
 * Puts Dokka's pages about the SDK (D-0373) into the built site, in the docs' look. The SDK's own jar has none of that,
 * since it is under another licence than OgCloud's own.
 */
const [folder] = process.argv.slice(2);
if (folder === undefined) throw new Error("name the folder of the built site");
const repository = resolve(import.meta.dirname, "../../..");
const read = (file: string, encoding: BufferEncoding = "utf8") =>
  readFileSync(join(repository, file), encoding);
const pages = join(resolve(folder), sdkReference);
cpSync(join(repository, "integrations/sdk/build/dokka/html"), pages, {
  recursive: true,
});

// Both files are Dokka's own places for a logo; every page loads them last.
const mascot = read("packages/ui/src/assets/mascot-256.png", "base64");
writeFileSync(
  join(pages, "images/logo-icon.svg"),
  `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 256 256"><image width="256" height="256" href="data:image/png;base64,${mascot}"/></svg>`,
);
const look = [
  read("packages/tokens/src/generated/variables.css"),
  read("docs/site/src/sdk-reference.css"),
];
for (const typeface of ["next", "mono"]) {
  const font = `packages/ui/node_modules/@fontsource-variable/atkinson-hyperlegible-${typeface}`;
  cpSync(join(repository, font, "files"), join(pages, "fonts"), {
    recursive: true,
  });
  look.push(read(`${font}/index.css`).replaceAll("./files/", "../fonts/"));
}
appendFileSync(join(pages, "styles/logo-styles.css"), look.join("\n"));
