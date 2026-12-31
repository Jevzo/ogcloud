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
import { Callout } from "fumadocs-ui/components/callout";
import { Fragment, type ReactNode } from "react";
import { anchor, loadContract } from "../api/contract.ts";

/** The files that are a call's whole body or answer, by their type. */
const files: Record<string, string> = {
  "application/gzip": "template.tar.gz",
  "application/zip": "pack.zip",
  "application/x-modrinth-modpack+zip": "pack.mrpack",
};

const stream = "text/event-stream";

const codeUsages = createCodeUsageGeneratorRegistry();
/** As on the page "Use the API": the token stands in a variable, and curl knows by itself what a GET is. */
codeUsages.add("curl", {
  ...curl,
  generate: (request, context) =>
    curl
      .generate(request, context)
      .replace("curl -X GET ", "curl ")
      .replace("'Authorization: Bearer '", '"Authorization: Bearer $TOKEN"'),
});

const Calls = createOpenAPIPage({
  loadDocument: loadContract,
  codeUsages,
  generateTypeScriptDefinitions: false,
  components: { Operation: Call },
});

/** Every call of one area. */
export function ApiReference({ operations }: { operations: OperationItem[] }) {
  return <Calls document="api" payload={{}} operations={operations} />;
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
  const { title, description, method, path, security, operation, ...call } =
    useOperation();
  const { Heading, Markdown } = useComponents();
  const id = anchor(title);
  const answer = call.responses[0];
  const text = description && <Markdown md={description} />;
  return (
    <section className="flex flex-col gap-x-8 gap-y-4 @4xl:flex-row @4xl:items-start">
      <div className="prose-no-margin flex min-w-0 flex-1 flex-col gap-4">
        <Heading id={id} depth={2} className="my-0!">
          {title}
        </Heading>
        {operation.deprecated ? (
          <Callout type="warn" title="Marked for removal" className="my-0!">
            {text}
          </Callout>
        ) : (
          text && <div className="prose-no-margin">{text}</div>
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
          <Access ways={security} />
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
                  description={item.description}
                  media={item}
                  sent
                />
              ))}
            </div>
          </Part>
        ))}
        {Object.entries(call.requestBody?.content ?? {}).map(([type, media]) =>
          type in files ? (
            <Part key={type} title={`Send the file itself, as ${type}`} />
          ) : (
            <Part key={type} title={`Send, as ${type}`}>
              <Shape id={`${id}.body`} media={media} sent />
            </Part>
          ),
        )}
        {answer && <Answer id={`${id}.answer`} answer={answer} />}
      </div>
      <Examples />
    </section>
  );
}

/** Any one of the ways in will do: one without a scope takes every token, and without any way no token is asked for. */
function Access({ ways }: { ways: { scopes: string[] }[][] }) {
  if (ways.length === 0) return "Needs no token";
  const scopes = ways.flatMap(([way]) => way?.scopes ?? []);
  if (scopes.length === 0) return "Needs a token, whatever it may do";
  return (
    <>
      Needs{" "}
      {scopes.map((scope, index) => (
        <Fragment key={scope}>
          {index > 0 && (index === scopes.length - 1 ? " or " : ", ")}
          <code>{scope}</code>
        </Fragment>
      ))}
    </>
  );
}

function Answer({ id, answer }: { id: string; answer: OperationResponse }) {
  const { resolve } = useOpenAPI().doc;
  const [body] = Object.entries(answer.content);
  if (!body) return <Part title={`Answers ${answer.status}`} />;
  const [type, media] = body;
  if (type in files)
    return <Part title={`Answers ${answer.status} with the file itself`} />;
  const schema = media.schema && resolve(media.schema);
  const list = typeof schema === "object" && schema.type === "array";
  const kind = type === stream ? " a stream of" : list ? " a list of" : "";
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
  /** A parameter's own; a schema brings its own along. */
  description?: string | undefined;
  /** Whether the script sends it, or gets it. */
  sent?: boolean;
}

function Shape({
  id,
  media,
  name,
  required = false,
  description,
  sent = false,
}: ShapeProps) {
  const { SchemaUI, Markdown, CodeBlock } = useComponents();
  const { resolve } = useOpenAPI().doc;
  if (media.schema === undefined) return null;
  const given = resolve(media.schema);
  const schema =
    description && typeof given === "object"
      ? { ...given, description }
      : given;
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

/** With what curl needs for files and streams, which the example's maker does not know of. */
function command(request: string, sent: string, got: string): string {
  const options = [
    sent in files && `-H 'Content-Type: ${sent}'`,
    sent in files && `-T ${files[sent]}`,
    got in files && `-o ${files[got]}`,
    got === stream && "-N",
  ];
  return [request, ...options.filter(Boolean)].join(" \\\n  ");
}

function Examples() {
  const { CodeBlock } = useComponents();
  const { requestBody, responses } = useOperation();
  const [sent = ""] = Object.keys(requestBody?.content ?? {});
  const [got = ""] = Object.keys(responses[0]?.content ?? {});
  const request = useCodeUsage("curl");
  const sample = useResponseExamples()[0]?.examples?.[0]?.sample;
  const answer = got in files || got === stream ? undefined : sample;
  return (
    <div className="flex min-w-0 flex-col gap-4 *:my-0! @4xl:sticky @4xl:top-[calc(var(--fd-docs-row-3,0px)+1rem)] @4xl:w-[25rem]">
      {request && (
        <CodeBlock
          lang="bash"
          code={command(request, sent, got)}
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
