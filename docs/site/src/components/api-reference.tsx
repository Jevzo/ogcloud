import type { MediaTypeObject, OperationItem } from "fumadocs-openapi";
import { useComponents, useOpenAPI } from "fumadocs-openapi";
import {
  OperationProvider,
  type OperationResponse,
  type PageOperationProps,
  useCodeUsage,
  useOperation,
  useResponseExamples,
} from "fumadocs-openapi/operation";
import { createCodeUsageGeneratorRegistry } from "fumadocs-openapi/requests/generators";
import { curl } from "fumadocs-openapi/requests/generators/curl";
import { createOpenAPIPage } from "fumadocs-openapi/ui";
import type { ReactNode } from "react";
import { anchor, loadContract } from "../api/contract.ts";

/** The files a call may take as its whole body, by their type. */
const files: Record<string, string> = {
  "application/gzip": "template.tar.gz",
  "application/zip": "pack.zip",
  "application/x-modrinth-modpack+zip": "pack.mrpack",
};

const codeUsages = createCodeUsageGeneratorRegistry();
/** As on the page "Use the API": the token stands in a variable, and curl knows by itself what a GET is. */
codeUsages.add("curl", {
  ...curl,
  generate: (request, context) => {
    const type = request.bodyMediaType ?? "";
    const file = files[type];
    const command = curl
      .generate(request, context)
      .replace("curl -X GET ", "curl ")
      .replace("'Authorization: Bearer '", '"Authorization: Bearer $TOKEN"');
    return file
      ? `${command} \\\n  -H 'Content-Type: ${type}' \\\n  -T ${file}`
      : command;
  },
});

const Calls = createOpenAPIPage({
  loadDocument: loadContract,
  codeUsages,
  generateTypeScriptDefinitions: false,
  components: { Operation: Call },
});

/** Every call of one area. */
export default function ApiReference(props: { operations: OperationItem[] }) {
  return <Calls document="api" payload={{}} {...props} />;
}

function Call(props: PageOperationProps) {
  return (
    <OperationProvider {...props}>
      <CallText />
    </OperationProvider>
  );
}

const methodColours: Record<string, string> = {
  get: "text-fd-success",
  delete: "text-fd-error",
};

function CallText() {
  const { title, description, method, path, security, ...call } =
    useOperation();
  const { Heading, Markdown } = useComponents();
  const id = anchor(title);
  const answer = call.responses[0];
  return (
    <section className="flex flex-col gap-x-8 gap-y-4 @4xl:flex-row @4xl:items-start">
      <div className="prose-no-margin flex min-w-0 flex-1 flex-col gap-4">
        <Heading id={id} depth={2} className="my-0!">
          {title}
        </Heading>
        {description && (
          <div className="prose-no-margin">
            <Markdown md={description} />
          </div>
        )}
        <p className="not-prose overflow-x-auto rounded-lg border bg-fd-card px-3 py-2.5 font-mono text-[0.8125rem] whitespace-nowrap">
          <span
            className={`me-3 font-semibold ${methodColours[method] ?? "text-fd-primary"}`}
          >
            {method.toUpperCase()}
          </span>
          {path}
        </p>
        <p className="my-0! text-fd-muted-foreground">
          <Access scopes={security[0]?.[0]?.scopes} />
        </p>
        {call.parameters.map((group) => (
          <Part key={group.in} title={parameterTitles[group.in]}>
            <div className="rounded-xl border bg-fd-card px-3">
              {group.items.map((item) => (
                <Shape
                  key={item.name}
                  id={`${id}.${item.name}`}
                  name={item.name}
                  required={item.required ?? false}
                  media={item}
                  sent
                />
              ))}
            </div>
          </Part>
        ))}
        {Object.entries(call.requestBody?.content ?? {}).map(
          ([type, media]) => (
            <Part key={type} title={`Send, as ${type}`}>
              {type in files ? (
                <p className="my-0!">The file itself.</p>
              ) : (
                <Shape id={`${id}.body`} media={media} sent />
              )}
            </Part>
          ),
        )}
        {answer && <Answer id={`${id}.answer`} answer={answer} />}
      </div>
      <Examples />
    </section>
  );
}

/** Without scopes no token is asked for; with an empty list of them, any will do. */
function Access({ scopes }: { scopes: string[] | undefined }) {
  if (!scopes) return "Needs no token";
  return scopes[0] ? (
    <>
      Needs <code>{scopes[0]}</code>
    </>
  ) : (
    "Needs a token, whatever it may do"
  );
}

function Answer({ id, answer }: { id: string; answer: OperationResponse }) {
  const { resolve } = useOpenAPI().doc;
  const [body] = Object.entries(answer.content);
  if (!body) return <Part title={`Answers ${answer.status}`} />;
  const [type, media] = body;
  const schema = media.schema && resolve(media.schema);
  const list = typeof schema === "object" && schema.type === "array";
  const kind =
    type === "text/event-stream" ? " a stream of" : list ? " a list of" : "";
  return (
    <Part title={`Answers ${answer.status} with${kind}`}>
      <Shape id={id} media={media} />
    </Part>
  );
}

const parameterTitles = {
  path: "In the path",
  query: "In the query",
  header: "In the headers",
  cookie: "In the cookies",
};

function Part({ title, children }: { title: string; children?: ReactNode }) {
  return (
    <div className="mt-2 flex flex-col gap-2">
      <h3 className="my-0! text-base!">{title}</h3>
      {children}
    </div>
  );
}

interface ShapeProps {
  id: string;
  media: MediaTypeObject;
  name?: string;
  required?: boolean;
  /** Whether the script sends it, or gets it. */
  sent?: boolean;
}

function Shape({
  id,
  media,
  name,
  required = false,
  sent = false,
}: ShapeProps) {
  const { SchemaUI, Markdown, CodeBlock } = useComponents();
  const { resolve } = useOpenAPI().doc;
  if (media.schema === undefined) return null;
  const schema = resolve(media.schema);
  const list = typeof schema === "object" && schema.type === "array";
  return (
    <SchemaUI
      root={list && schema.items ? resolve(schema.items) : schema}
      client={{
        name: name ?? "body",
        as: name ? "property" : "body",
        required,
        rootId: id,
      }}
      readOnly={!sent}
      writeOnly={sent}
      renderMarkdown={(md) => <Markdown md={md} />}
      renderCodeblock={(block) => <CodeBlock {...block} />}
    />
  );
}

function Examples() {
  const { CodeBlock } = useComponents();
  const request = useCodeUsage("curl");
  const answer = useResponseExamples()[0]?.examples?.[0]?.sample;
  return (
    <div className="flex min-w-0 flex-col gap-4 *:my-0! @4xl:sticky @4xl:top-[calc(var(--fd-docs-row-3,0px)+1rem)] @4xl:w-[25rem]">
      {request && (
        <CodeBlock
          lang="bash"
          code={request}
          codeblock={{ title: "Example" }}
        />
      )}
      {answer !== undefined && (
        <CodeBlock
          lang="json"
          code={JSON.stringify(answer, null, 2)}
          codeblock={{ title: "Its answer" }}
        />
      )}
    </div>
  );
}
