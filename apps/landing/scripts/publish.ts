import { globSync, readFileSync } from "node:fs";
import { extname, join, resolve } from "node:path";
import { siteUrl } from "../src/address.ts";
import { publish } from "./cloudflare.ts";

/** Puts the built page live at Cloudflare (D-0357): `CLOUDFLARE_ACCOUNT_ID` and `CLOUDFLARE_API_TOKEN` say where. */
const root = resolve(import.meta.dirname, "..");
const built = join(root, "dist/client");
const WORKER = "ogcloud-landing";
const TYPES: Record<string, string> = {
  ".css": "text/css; charset=utf-8",
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".png": "image/png",
  ".ttf": "font/ttf",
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

const files = globSync("**/*", { cwd: built, withFileTypes: true })
  .filter((entry) => entry.isFile())
  .map((entry) => join(entry.parentPath, entry.name));
if (files.length === 0) throw new Error(`${built} is empty, build it first`);

const { uploaded } = await publish({
  account: setting("CLOUDFLARE_ACCOUNT_ID"),
  token: setting("CLOUDFLARE_API_TOKEN"),
  name: WORKER,
  hostname: new URL(siteUrl).hostname,
  headers: readFileSync(join(root, "_headers"), "utf8"),
  assets: files.map((file) => ({
    path: file.slice(built.length),
    type: typeOf(file),
    content: readFileSync(file),
  })),
});
console.log(`${files.length} files are live, ${uploaded} of them new`);
