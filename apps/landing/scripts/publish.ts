import { globSync, readFileSync } from "node:fs";
import { extname, join, resolve } from "node:path";
import { demoUrl, siteUrl } from "../src/address.ts";
import { publish } from "./cloudflare.ts";

/**
 * Puts one of the built sites live at Cloudflare (D-0357), the one named on the command line: `CLOUDFLARE_ACCOUNT_ID` and
 * `CLOUDFLARE_API_TOKEN` say where.
 */
const apps = resolve(import.meta.dirname, "../..");
const SITES = {
  landing: {
    worker: "ogcloud-landing",
    url: siteUrl,
    built: join(apps, "landing/dist/client"),
    headers: join(apps, "landing/_headers"),
    missing: "404-page",
  },
  demo: {
    worker: "ogcloud-demo",
    url: demoUrl,
    built: join(apps, "web/dist-demo"),
    headers: join(apps, "web/demo/_headers"),
    missing: "single-page-application",
  },
} as const;
const TYPES: Record<string, string> = {
  ".css": "text/css; charset=utf-8",
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".png": "image/png",
  ".ttf": "font/ttf",
  ".txt": "text/plain; charset=utf-8",
  ".woff2": "font/woff2",
};

function setting(name: string): string {
  const value = process.env[name];
  if (!value) throw new Error(`${name} is not set`);
  return value;
}

function typeOf(file: string): string {
  const type = TYPES[extname(file)];
  if (!type) throw new Error(`no content type is known for ${file}`);
  return type;
}

const chosen = process.argv[2] ?? "";
if (!Object.hasOwn(SITES, chosen))
  throw new Error(`name a site to publish: ${Object.keys(SITES).join(" or ")}`);
const { worker, url, built, headers, missing } =
  SITES[chosen as keyof typeof SITES];

const files = globSync("**/*", { cwd: built, withFileTypes: true })
  .filter((entry) => entry.isFile())
  .map((entry) => join(entry.parentPath, entry.name));
if (files.length === 0) throw new Error(`${built} is empty, build it first`);

const { uploaded } = await publish({
  account: setting("CLOUDFLARE_ACCOUNT_ID"),
  token: setting("CLOUDFLARE_API_TOKEN"),
  name: worker,
  hostname: new URL(url).hostname,
  headers: readFileSync(headers, "utf8"),
  missing,
  assets: files.map((file) => ({
    path: file.slice(built.length),
    type: typeOf(file),
    content: readFileSync(file),
  })),
});
console.log(`${files.length} files are live, ${uploaded} of them new`);
