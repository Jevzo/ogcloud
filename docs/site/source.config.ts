import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { defineConfig } from "fumadocs-mdx/config";

const repositoryFile = (name: string) =>
  readFileSync(resolve(import.meta.dirname, "../..", name), "utf8");

function found(file: string, pattern: RegExp): string {
  const version = pattern.exec(repositoryFile(file))?.[1];
  if (!version) throw new Error(`${file} names no ${pattern}`);
  return version;
}

/** What `@@NAME@@` stands for in a page, so that no version is typed into a text. */
const versions: Record<string, string> = {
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
};

interface Node {
  value?: string;
  children?: Node[];
}

function fillVersions(node: Node) {
  if (node.value)
    node.value = node.value.replace(/@@([A-Z0-9]+)@@/g, (_, name: string) => {
      const version = versions[name];
      if (!version) throw new Error(`no version is called @@${name}@@`);
      return version;
    });
  node.children?.forEach(fillVersions);
}

export default defineConfig({
  mdxOptions: { remarkPlugins: (plugins) => [() => fillVersions, ...plugins] },
});
