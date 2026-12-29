import { execFileSync } from "node:child_process";
import { rmSync } from "node:fs";
import { join, resolve } from "node:path";
import type { Plugin } from "vite";

/** Where every built site has the licences of what its pages carry of others (D-0360). */
const THIRD_PARTY = "third-party.txt";
const LIST = "third-party.json";
const repository = resolve(import.meta.dirname, "../../..");
// What comes along without code that Vite would list: the kit's typefaces and Tailwind's base styles.
const STYLES = [
  "@fontsource-variable/atkinson-hyperlegible-next",
  "@fontsource-variable/atkinson-hyperlegible-mono",
  "tailwindcss",
];
const MONOCRAFT =
  "Monocraft|4.2|OFL-1.1|https://github.com/IdreesInc/Monocraft|packages/ui/src/fonts/Monocraft-LICENSE.txt";

/** How the static sites render: every page that a link leads to, the list above being none. */
export const everyPage = {
  enabled: true,
  crawlLinks: true,
  failOnError: true,
  filter: ({ path }: { path: string }) => path !== `/${THIRD_PARTY}`,
};

/**
 * Puts those licences beside the built pages, and fails the build when one is missing. Needs mise's Go. `others` came to a
 * site without Vite, each as `name|version|licence|source|file`.
 */
export function thirdParty(...others: string[]): Plugin {
  return {
    name: "ogcloud:third-party",
    apply: "build",
    // Not for the server a site is rendered with, which nobody gets.
    applyToEnvironment: ({ name }) => name === "client",
    configEnvironment: (name) =>
      name === "client" ? { build: { license: { fileName: LIST } } } : null,
    writeBundle({ dir }) {
      if (dir === undefined) throw new Error("the build has no folder");
      const list = resolve(dir, LIST);
      const packages = STYLES.flatMap((name) => [
        "-npm",
        join("packages/ui/node_modules", name),
      ]);
      execFileSync(
        "go",
        [
          "run",
          "./data-plane/pkg/cmd/notices",
          "-vite",
          list,
          ...packages,
          ...[MONOCRAFT, ...others].flatMap((other) => ["-other", other]),
          resolve(dir, THIRD_PARTY),
        ],
        { cwd: repository, stdio: "inherit" },
      );
      rmSync(list);
    },
  };
}
