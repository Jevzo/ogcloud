import type { JobView, RuntimeProfileView } from "@ogcloud/api-client";
import {
  getImportServerPackUrl,
  getImportUploadUrl,
} from "@ogcloud/api-client";
import { useImportModrinthHook } from "@ogcloud/api-client/react";
import type { Uploads } from "../../upload.tsx";

/** The runtimes that load mods (D-0263); every other group refuses packs. */
const MOD_PLATFORMS: readonly RuntimeProfileView["platform"][] = [
  "FABRIC",
  "NEOFORGE",
];

export function takesPacks(
  profile: RuntimeProfileView | undefined,
): profile is RuntimeProfileView {
  return profile !== undefined && MOD_PLATFORMS.includes(profile.platform);
}

/** A pack file's kind by its name. Browsers name zips differently, so the type sent is ours, not the file's. */
const FILE_KINDS = [
  {
    extension: ".mrpack",
    contentType: "application/x-modrinth-modpack+zip",
    url: getImportUploadUrl,
  },
  {
    extension: ".zip",
    contentType: "application/zip",
    url: getImportServerPackUrl,
  },
] as const;

export const PACK_FILES = FILE_KINDS.map((kind) => kind.extension).join(",");

const kindOf = (file: File) =>
  FILE_KINDS.find((kind) => file.name.toLowerCase().endsWith(kind.extension));

export const isPackFile = (file: File) => kindOf(file) !== undefined;

/** The pack to import: a release on Modrinth, or a file from this computer (D-0265, D-0266). */
export type PackChoice =
  | { from: "modrinth"; versionId: string; name: string }
  | { from: "file"; file: File };

export const packName = (pack: PackChoice): string =>
  pack.from === "file" ? pack.file.name : pack.name;

/** Starts an import, whose job tells how it goes; it answers undefined for a file that somebody stopped sending. */
export function usePackImport(
  send: Uploads["send"],
): (groupId: string, pack: PackChoice) => Promise<JobView | undefined> {
  const importModrinth = useImportModrinthHook();
  return async (groupId, pack) => {
    if (pack.from === "modrinth")
      return (await importModrinth(groupId, { versionId: pack.versionId }))
        .data;
    const kind = kindOf(pack.file);
    if (kind === undefined)
      throw new Error(`${pack.file.name} cannot be uploaded as a modpack`);
    return send<JobView>(pack.file, kind.url(groupId), kind.contentType);
  };
}
