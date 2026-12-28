import { createHash } from "node:crypto";

const API = "https://api.cloudflare.com/client/v4";
/** How long a hash Cloudflare takes at most, in hexadecimal digits. */
const HASH_LENGTH = 32;

export interface Asset {
  /** The file's path in the site, with a leading slash. */
  path: string;
  type: string;
  content: Buffer;
}

interface Site {
  account: string;
  token: string;
  /** The Worker that holds the site. */
  name: string;
  /** The address people open. */
  hostname: string;
  assets: readonly Asset[];
  /** Cloudflare's `_headers` file. */
  headers: string;
  /** What an unknown address gets: the site's 404 page, or the one page of an app that routes by itself. */
  missing: "404-page" | "single-page-application";
  request?: typeof fetch;
}

/** The type belongs to the hash: a file keeps the one it was first uploaded with. */
const hashOf = ({ type, content }: Asset) =>
  createHash("sha256")
    .update(type)
    .update("\0")
    .update(content)
    .digest("hex")
    .slice(0, HASH_LENGTH);

/**
 * Replaces the site at Cloudflare with these files, through its API for direct uploads: it asks which of them are new,
 * takes those, and then puts all of them live at once, at the site's own address only.
 */
export async function publish(site: Site): Promise<{ uploaded: number }> {
  const { account, token, name, hostname, assets, headers, missing } = site;
  const { request = fetch } = site;
  const worker = `/accounts/${account}/workers/scripts/${name}`;
  const call = async (
    method: string,
    path: string,
    bearer: string,
    body: FormData | string,
  ) => {
    const response = await request(`${API}${path}`, {
      method,
      headers: {
        Authorization: `Bearer ${bearer}`,
        ...(typeof body === "string" && { "Content-Type": "application/json" }),
      },
      body,
    });
    const text = await response.text();
    // Cloudflare's answers to a refusal name the reason and never the token.
    if (!response.ok)
      throw new Error(`${method} ${path} answered ${response.status}: ${text}`);
    return JSON.parse(text).result;
  };

  const byHash = new Map(assets.map((asset) => [hashOf(asset), asset]));
  const manifest = Object.fromEntries(
    assets.map((asset) => [
      asset.path,
      { hash: hashOf(asset), size: asset.content.length },
    ]),
  );
  const session: { jwt: string; buckets?: string[][] } = await call(
    "POST",
    `${worker}/assets-upload-session`,
    token,
    JSON.stringify({ manifest }),
  );

  const buckets = session.buckets ?? [];
  // Without anything new the session's own token already says that all is there.
  let complete = buckets.length === 0 ? session.jwt : undefined;
  for (const bucket of buckets) {
    const form = new FormData();
    for (const hash of bucket) {
      const asset = byHash.get(hash);
      if (!asset)
        throw new Error(`Cloudflare asks for an unknown file: ${hash}`);
      const content = asset.content.toString("base64");
      form.append(hash, new File([content], hash, { type: asset.type }));
    }
    const answer: { jwt?: string } = await call(
      "POST",
      `/accounts/${account}/workers/assets/upload?base64=true`,
      session.jwt,
      form,
    );
    complete = answer?.jwt ?? complete;
  }
  if (!complete) throw new Error("Cloudflare did not take every file");

  const form = new FormData();
  const metadata = {
    assets: {
      jwt: complete,
      config: {
        html_handling: "auto-trailing-slash",
        not_found_handling: missing,
        _headers: headers,
      },
    },
  };
  form.append(
    "metadata",
    new Blob([JSON.stringify(metadata)], { type: "application/json" }),
  );
  await call("PUT", worker, token, form);
  // Changes nothing once the address belongs to the site; the first time it makes the DNS record and the certificate.
  await call(
    "PUT",
    `/accounts/${account}/workers/domains`,
    token,
    JSON.stringify({ hostname, service: name, previews_enabled: false }),
  );
  return { uploaded: buckets.flat().length };
}
