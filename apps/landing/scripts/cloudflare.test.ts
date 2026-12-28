import assert from "node:assert/strict";
import { test } from "node:test";
import { publish } from "./cloudflare.ts";

const page = {
  path: "/index.html",
  type: "text/html; charset=utf-8",
  content: Buffer.from("<p>hi</p>"),
};
const style = { path: "/a.css", type: "text/css", content: Buffer.from("p{}") };

interface Sent {
  method: string;
  path: string;
  bearer: string | null;
  body: FormData | string;
}

/** Cloudflare, as its guide to direct uploads describes it; `lacks` names the paths it has no file for yet. */
function cloudflare(lacks: string[], perBucket = 1) {
  const sent: Sent[] = [];
  const answer = (status: number, result: unknown) =>
    new Response(JSON.stringify({ success: status < 400, result }), { status });
  let left = 0;
  const request: typeof fetch = async (url, init) => {
    const { pathname } = new URL(String(url));
    const body = init?.body as FormData | string;
    sent.push({
      method: init?.method ?? "GET",
      path: pathname.replace("/client/v4/accounts/account/workers/", ""),
      bearer: new Headers(init?.headers).get("Authorization"),
      body,
    });
    if (pathname.endsWith("/assets-upload-session")) {
      const { manifest } = JSON.parse(String(body));
      const missing = lacks.map((path) => manifest[path].hash);
      const buckets: string[][] = [];
      while (missing.length > 0) buckets.push(missing.splice(0, perBucket));
      left = buckets.length;
      return answer(200, {
        jwt: left === 0 ? "complete" : "session",
        buckets,
      });
    }
    if (pathname.endsWith("/assets/upload")) {
      left -= 1;
      return left === 0 ? answer(201, { jwt: "complete" }) : answer(202, {});
    }
    return answer(200, {});
  };
  return { sent, request };
}

const site = (request: typeof fetch) => ({
  account: "account",
  token: "token",
  name: "site",
  hostname: "example.com",
  assets: [page, style],
  headers: "/*\n  X-Frame-Options: DENY\n",
  missing: "404-page" as const,
  request,
});

async function metadataOf({ body }: Sent) {
  assert.ok(body instanceof FormData);
  const metadata = body.get("metadata");
  assert.ok(metadata instanceof Blob);
  return JSON.parse(await metadata.text());
}

test("uploads what is new and puts the whole site live", async () => {
  const { sent, request } = cloudflare(["/index.html", "/a.css"]);
  assert.deepEqual(await publish(site(request)), { uploaded: 2 });
  assert.deepEqual(
    sent.map(({ method, path, bearer }) => [method, path, bearer]),
    [
      ["POST", "scripts/site/assets-upload-session", "Bearer token"],
      ["POST", "assets/upload", "Bearer session"],
      ["POST", "assets/upload", "Bearer session"],
      ["PUT", "scripts/site", "Bearer token"],
      ["PUT", "domains", "Bearer token"],
    ],
  );
  assert.deepEqual(JSON.parse(String(sent.at(-1)?.body)), {
    hostname: "example.com",
    service: "site",
    previews_enabled: false,
  });
  const first = sent[1]?.body;
  assert.ok(first instanceof FormData);
  const [[name, file] = []] = [...first];
  assert.match(String(name), /^[0-9a-f]{32}$/);
  assert.ok(file instanceof File);
  assert.equal(file.type, page.type);
  assert.equal(
    Buffer.from(await file.text(), "base64").toString(),
    "<p>hi</p>",
  );
});

test("a site without anything new goes live without an upload", async () => {
  const { sent, request } = cloudflare([]);
  assert.deepEqual(await publish(site(request)), { uploaded: 0 });
  const [, live, domain] = sent;
  assert.equal(domain?.path, "domains");
  assert.ok(live);
  assert.deepEqual(await metadataOf(live), {
    assets: {
      jwt: "complete",
      config: {
        html_handling: "auto-trailing-slash",
        not_found_handling: "404-page",
        _headers: "/*\n  X-Frame-Options: DENY\n",
      },
    },
  });
});

test("a refusal says why and puts nothing live", async () => {
  const paths: string[] = [];
  const request: typeof fetch = async (url) => {
    paths.push(String(url));
    return new Response('{"errors":[{"message":"Authentication error"}]}', {
      status: 403,
    });
  };
  await assert.rejects(
    publish(site(request)),
    /answered 403: .*Authentication error/,
  );
  assert.equal(paths.length, 1);
});
