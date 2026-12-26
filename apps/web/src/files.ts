import { ApiError, problemIn } from "@ogcloud/api-client";
import { type ApiConnection, withToken } from "@ogcloud/api-client/react";
import { Unreachable } from "@ogcloud/auth";

/**
 * Sends a file as a request body and reports how much went out; fetch cannot report upload progress, so this uses
 * XMLHttpRequest. Answers outside 2xx throw an ApiError like every other call (D-0189); aborting the signal ends the
 * upload.
 */
export function uploadWithProgress<T>(
  connection: ApiConnection,
  path: string,
  file: Blob,
  contentType: string,
  onProgress: (sent: number, total: number) => void,
  signal?: AbortSignal,
): Promise<T> {
  return withToken(connection, (options) =>
    upload(options, path, file, contentType, onProgress, signal),
  );
}

function upload<T>(
  { origin = "", token }: { origin?: string; token?: string },
  path: string,
  file: Blob,
  contentType: string,
  onProgress: (sent: number, total: number) => void,
  signal: AbortSignal | undefined,
): Promise<T> {
  signal?.throwIfAborted();
  return new Promise<T>((resolve, reject) => {
    const request = new XMLHttpRequest();
    request.open("POST", `${origin}${path}`);
    if (token !== undefined)
      request.setRequestHeader("Authorization", `Bearer ${token}`);
    request.setRequestHeader("Content-Type", contentType);
    request.upload.onprogress = (event) =>
      onProgress(event.loaded, event.total);
    request.onerror = () => reject(new Unreachable(`POST ${path}`));
    request.onabort = () => reject(new Error(`POST ${path} was cancelled`));
    request.onload = () => {
      const text = request.responseText;
      if (request.status < 200 || request.status >= 300) {
        reject(
          new ApiError("POST", path, request.status, problemIn(text), text),
        );
        return;
      }
      try {
        resolve(JSON.parse(text) as T);
      } catch (error) {
        reject(
          new Error(`POST ${path} answered ${request.status} without JSON`, {
            cause: error,
          }),
        );
      }
    };
    signal?.addEventListener("abort", () => request.abort(), { once: true });
    request.send(file);
  });
}

/** Lets the browser download what [url] answers, with its own progress; the API names the file. */
export function openDownload(url: string): void {
  clickLink(url, "");
}

/** Saves data as an indented JSON file, such as a privacy export (D-0107). */
export function saveJson(data: unknown, filename: string): void {
  saveBlob(
    new Blob([JSON.stringify(data, null, 2)], { type: "application/json" }),
    filename,
  );
}

// Some browsers read the blob only after the click returns, so it stays valid for a while.
const REVOKE_AFTER_MS = 60_000;

function saveBlob(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob);
  clickLink(url, filename);
  setTimeout(() => URL.revokeObjectURL(url), REVOKE_AFTER_MS);
}

// As a download even an answer that turns out to be an error leaves the page where it is.
function clickLink(url: string, filename: string): void {
  const link = document.createElement("a");
  link.href = url;
  link.download = filename;
  link.click();
}
