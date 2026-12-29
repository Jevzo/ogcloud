import { defineConfig } from "fumadocs-mdx/config";
import { versions } from "./src/versions.ts";

/** What `@@NAME@@` stands for in a page, so that no version is typed into a text. */
const values = new Map(Object.entries(versions));

interface Node {
  value?: string;
  children?: Node[];
}

function fillVersions(node: Node) {
  if (node.value)
    node.value = node.value.replace(/@@([A-Z0-9]+)@@/g, (_, name: string) => {
      const version = values.get(name);
      if (!version) throw new Error(`no version is called @@${name}@@`);
      return version;
    });
  node.children?.forEach(fillVersions);
}

export default defineConfig({
  mdxOptions: { remarkPlugins: (plugins) => [() => fillVersions, ...plugins] },
});
