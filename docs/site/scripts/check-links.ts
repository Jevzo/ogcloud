import { existsSync, globSync, readFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { sourceUrl } from "../src/site.ts";

const site = resolve(import.meta.dirname, "../dist/client");
const repository = resolve(import.meta.dirname, "../../..");
const sourcePath = new URL(sourceUrl).pathname;
const attributes = (html: string, name: string) =>
  [...html.matchAll(new RegExp(` ${name}="([^"]*)"`, "g"))].map(
    ([, value = ""]) => value.replaceAll("&amp;", "&"),
  );

// 404.html is the frame without a page, whose links every other page has too.
const pages = new Map(
  globSync("**/*.html", { cwd: site, exclude: ["404.html"] }).map((file) => [
    `/${file.replace(/(^|\/)index\.html$/, "$1")}`,
    readFileSync(join(site, file), "utf8"),
  ]),
);

function problem(link: string, from: string): string | undefined {
  if (link.startsWith(sourceUrl))
    return existsSync(
      join(repository, new URL(link).pathname.slice(sourcePath.length)),
    )
      ? undefined
      : "no such file in the repository";
  if (!/^[/#.]/.test(link)) return undefined;
  const { pathname, hash } = new URL(link, `https://site${from}`);
  const target = pages.get(pathname);
  if (target === undefined)
    return existsSync(join(site, pathname)) && !pathname.endsWith("/")
      ? undefined
      : "no such page";
  const heading = decodeURIComponent(hash.slice(1));
  return heading === "" || attributes(target, "id").includes(heading)
    ? undefined
    : "no such heading";
}

/** Every link of the built site that leads nowhere: to a page, a heading, or a file of this repository. */
const broken = [...pages].flatMap(([from, html]) =>
  [...new Set(attributes(html, "href"))].flatMap((link) => {
    const reason = problem(link, from);
    return reason ? [`${from}: ${link} (${reason})`] : [];
  }),
);
if (broken.length > 0) {
  console.error(`Broken links:\n${broken.join("\n")}`);
  process.exit(1);
}
console.log(`${pages.size} pages, every link leads somewhere`);
