import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import {
  type Call,
  type CaseFileView,
  type CaseView,
  caseAddFile,
  caseFileTicket,
  caseList,
  getCaseFileGetUrl,
} from "@ogcloud/api-client";
import { expectStatus } from "./api.ts";
import { send } from "./http.ts";
import type { Target } from "./target.ts";
import { eventually } from "./wait.ts";

const PNG_SIGNATURE = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a];
/** More than storage takes in one piece, as films are. */
const PICTURE_BYTES = 20_000_000;

/** The one case about the player that nobody has closed yet. */
export function openCaseAbout(api: Call, uuid: string): Promise<CaseView> {
  return eventually("a case about the player", async () => {
    const { items } = expectStatus(
      await caseList({ playerUuid: uuid, state: ["OPEN", "TAKEN"] }, api),
      200,
      "Listing the cases",
    );
    assert.ok(items.length <= 1, "One case holds every report");
    return items[0];
  });
}

/** A picture by its first bytes, which are all that OgCloud looks at. */
export function picture(): Buffer<ArrayBuffer> {
  return Buffer.concat([
    Buffer.from(PNG_SIGNATURE),
    randomBytes(PICTURE_BYTES),
  ]);
}

export async function addFile(
  api: Call,
  caseId: string,
  name: string,
  content: Buffer<ArrayBuffer>,
): Promise<CaseFileView> {
  const added = await caseAddFile(caseId, { name }, new Blob([content]), api);
  return expectStatus(added, 201, `Adding ${name} to the case`);
}

/** Takes a file as a page does: nothing but the ticket in the address says who asks. */
export async function viewFile(
  target: Target,
  api: Call,
  caseId: string,
  fileId: string,
  headers: Readonly<Record<string, string>> = {},
): Promise<Response> {
  const { ticket } = expectStatus(
    await caseFileTicket(caseId, api),
    200,
    "Getting a ticket for the case's files",
  );
  const address = getCaseFileGetUrl(fileId, { ticket });
  return send(`${target.origin}${address}`, { headers });
}

export async function bytesOf(response: Response): Promise<Buffer> {
  return Buffer.from(await response.arrayBuffer());
}
