import { relative, resolve } from "node:path";
import { createOpenAPI } from "fumadocs-openapi/server";
import type { Plugin } from "vite";

const file = resolve(
  import.meta.dirname,
  "../../../../contracts/openapi/openapi.yaml",
);
const id = "virtual:api-contract";

/** The API's contract as one chunk, which the build reads and the browser loads once, on the first page that needs it. */
export function apiContract(): Plugin {
  return {
    name: "ogcloud:api-contract",
    resolveId: (source) => (source === id ? `\0${id}` : undefined),
    async load(module) {
      if (module !== `\0${id}`) return;
      this.addWatchFile(file);
      const contract = relative(process.cwd(), file);
      const { bundled } = await createOpenAPI({ input: [contract] }).getSchema(
        contract,
      );
      return `export default ${JSON.stringify(bundled)}`;
    },
  };
}
