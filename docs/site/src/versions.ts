import { readFileSync } from "node:fs";
import { resolve } from "node:path";

const repositoryFile = (name: string) =>
  readFileSync(resolve(import.meta.dirname, "../../..", name), "utf8");

function found(file: string, pattern: RegExp): string {
  const version = pattern.exec(repositoryFile(file))?.[1];
  if (!version) throw new Error(`${file} names no ${pattern}`);
  return version;
}

/** The versions the pages name, each from the one place in the repository that pins it. */
export const versions = {
  // docs.yml names the newest release that is out; elsewhere the repository's own version will do.
  RELEASE:
    process.env.OGCLOUD_DOCS_RELEASE ??
    JSON.parse(repositoryFile(".release-please-manifest.json"))["."],
  K3S: found("testing/images.properties", /^k3s=.*:(v[\d.]+-k3s\d+)$/m).replace(
    "-",
    "+",
  ),
  PAPER: found("gradle/libs.versions.toml", /^paper-api = "(.+)"$/m),
  VELOCITY: found("images/docker-bake.json", /\/velocity:([\d.]+)-/),
  DOKKA: found("gradle/libs.versions.toml", /^dokka = "(.+)"$/m),
};
