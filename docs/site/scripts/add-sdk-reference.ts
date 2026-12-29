import { appendFileSync, cpSync, readFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { sdkReference } from "../src/site.ts";

/** Puts Dokka's pages about the SDK (D-0373) into the built site, with the docs' typefaces, which the SDK's own jar lacks. */
const [folder] = process.argv.slice(2);
if (folder === undefined) throw new Error("name the folder of the built site");
const repository = resolve(import.meta.dirname, "../../..");
const pages = join(resolve(folder), sdkReference);
cpSync(join(repository, "integrations/sdk/build/dokka/html"), pages, {
  recursive: true,
});
for (const typeface of ["next", "mono"]) {
  const font = join(
    repository,
    `packages/ui/node_modules/@fontsource-variable/atkinson-hyperlegible-${typeface}`,
  );
  cpSync(join(font, "files"), join(pages, "fonts"), { recursive: true });
  appendFileSync(
    join(pages, "styles/reference.css"),
    readFileSync(join(font, "index.css"), "utf8").replaceAll(
      "./files/",
      "../fonts/",
    ),
  );
}
