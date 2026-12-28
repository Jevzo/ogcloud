import { existsSync, globSync, readFileSync } from "node:fs";
import { basename, dirname, join, resolve } from "node:path";
import { siteUrl as docsUrl, sourceUrl } from "../src/site.ts";

/** The folder of a built site, whose pages are checked. */
const [folder] = process.argv.slice(2);
if (folder === undefined) throw new Error("name the folder of the built site");
const site = resolve(folder);
const docs = resolve(import.meta.dirname, "../content");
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

/** Whether its folder's `meta.json` names a page, as it does those the build makes from the API's contract. */
function inSidebar(page: string): boolean {
  const folder = join(dirname(page), "meta.json");
  return (
    existsSync(folder) &&
    JSON.parse(readFileSync(folder, "utf8")).pages.includes(basename(page))
  );
}

function problem(link: string, from: string): string | undefined {
  if (link.startsWith(sourceUrl))
    return existsSync(
      join(repository, new URL(link).pathname.slice(sourcePath.length)),
    )
      ? undefined
      : "no such file in the repository";
  if (link.startsWith(docsUrl)) {
    const page = join(docs, new URL(link).pathname).replace(/\/$/, "");
    return existsSync(join(page, "index.mdx")) ||
      existsSync(`${page}.mdx`) ||
      inSidebar(page)
      ? undefined
      : "no such page in the docs";
  }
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

/** Every link of the built site that leads nowhere: to a page, a heading, the docs, or a file of this repository. */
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
