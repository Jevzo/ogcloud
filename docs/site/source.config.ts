import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { defineConfig } from "fumadocs-mdx/config";

const repositoryFile = (name: string) =>
  readFileSync(resolve(import.meta.dirname, "../..", name), "utf8");

function k3sVersion(): string {
  const [, version, build] =
    /^k3s=.*:(v[\d.]+)-(k3s\d+)$/m.exec(
      repositoryFile("testing/images.properties"),
    ) ?? [];
  if (!version) throw new Error("testing/images.properties names no k3s");
  return `${version}+${build}`;
}

/** What `@@NAME@@` stands for in a page, so that no version is typed into a text. */
const versions: Record<string, string> = {
  RELEASE: JSON.parse(repositoryFile(".release-please-manifest.json"))["."],
  K3S: k3sVersion(),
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
