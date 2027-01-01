import { existsSync, globSync, readFileSync } from "node:fs";
import { join, resolve, sep } from "node:path";
import { areas } from "../src/api/contract.ts";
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

// Not pages of their own: the frame of all others, and what Dokka's pages load as their sidebar.
const frames = ["404.html", "sdk/navigation.html"];
const pages = new Map(
  globSync("**/*.html", { cwd: site, exclude: frames }).map((file) => [
    `/${file.replaceAll(sep, "/").replace(/(^|\/)index\.html$/, "$1")}`,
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
  if (link.startsWith(docsUrl)) {
    const page = join(docs, new URL(link).pathname.replace(/\/$/, ""));
    return existsSync(join(page, "index.mdx")) ||
      existsSync(`${page}.mdx`) ||
      areas.some(({ file }) => page === join(docs, "api", file))
      ? undefined
      : "no such page in the docs";
  }
  if (!/^[/#.]/.test(link)) return undefined;
  const { pathname, hash } = new URL(link, `https://site${from}`);
  const target = pages.get(pathname.replace(/\/index\.html$/, "/"));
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
  [
    ...new Set([...attributes(html, "href"), ...attributes(html, "src")]),
  ].flatMap((link) => {
    const reason = problem(link, from);
    return reason ? [`${from}: ${link} (${reason})`] : [];
  }),
);
if (broken.length > 0) {
  console.error(`Broken links:\n${broken.join("\n")}`);
  process.exit(1);
}
console.log(`${pages.size} pages, every link leads somewhere`);
