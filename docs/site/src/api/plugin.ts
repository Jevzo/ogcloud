import { relative, resolve } from "node:path";
import type { Document, MediaTypeObject } from "fumadocs-openapi";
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
      return `export default ${JSON.stringify(forReaders(bundled))}`;
    },
  };
}

type Schema = NonNullable<MediaTypeObject["schema"]>;

function forReaders(contract: Document): Document {
  for (const path of Object.values(contract.paths ?? {})) {
    const request = path?.put?.requestBody;
    if (!request || "$ref" in request) continue;
    const body = request.content?.["application/json"];
    if (body && "schema" in body && body.schema)
      body.schema = whole(contract, body.schema);
  }
  // The contract names no address, since every network has its own.
  return { ...contract, servers: [{ url: "https://play.example.com" }] };
}

/**
 * With every field asked for, since a `PUT` replaces all of them. The contract asks only for those that are never `null`,
 * and the examples hold just what is asked for.
 */
function whole(contract: Document, schema: Schema): Schema {
  if (typeof schema !== "object") return schema;
  const named =
    "$ref" in schema
      ? contract.components?.schemas?.[schema.$ref.split("/").at(-1) ?? ""]
      : schema;
  if (typeof named !== "object" || !("properties" in named)) return schema;
  const { properties = {} } = named;
  return {
    ...named,
    properties: Object.fromEntries(
      Object.entries(properties).map(([field, value]) => [
        field,
        whole(contract, value),
      ]),
    ),
    required: Object.keys(properties),
  };
}
