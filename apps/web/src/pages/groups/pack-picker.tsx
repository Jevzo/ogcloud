import type { RuntimeProfileView } from "@ogcloud/api-client";
import {
  Button,
  Field,
  Input,
  Loading,
  Segmented,
  Select,
  Value,
} from "@ogcloud/ui";
import { FileArchive, Package } from "lucide-react";
import { type ChangeEvent, useEffect, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { TYPING_PAUSE_MS, useDebounced } from "../../debounce.ts";
import { loadFailure } from "../../errors.ts";
import { useFormat } from "../../format.ts";
import { LoadFailed } from "../../load-failed.tsx";
import {
  type ModrinthPack,
  useModrinthPacks,
  useModrinthReleases,
} from "../../modrinth.ts";
import { isPackFile, PACK_FILES, type PackChoice } from "./pack-import.ts";

type Source = PackChoice["from"];

const PLACEHOLDER_PACKS: readonly ModrinthPack[] = ["a", "b", "c", "d"].map(
  (id) => ({
    project_id: id,
    title: "A modpack's name",
    description: "What the pack adds to the game, in a sentence or two",
    downloads: 1_000_000,
    server_side: "required",
  }),
);

interface PackPickerProps {
  profile: RuntimeProfileView;
  value: PackChoice | undefined;
  /** A stable function, such as a state's setter. */
  onValueChange: (value: PackChoice | undefined) => void;
}

/** Picks the modpack to import: one of Modrinth's that fits the group's runtime, or a file (D-0265, D-0266). */
export function PackPicker({ profile, value, onValueChange }: PackPickerProps) {
  const { t } = useTranslation("web");
  const [source, setSource] = useState<Source>(value?.from ?? "modrinth");
  return (
    <div className="flex flex-col gap-4">
      <Segmented
        label={t("templates.import.source")}
        options={[
          { value: "modrinth", label: t("templates.import.modrinth") },
          { value: "file", label: t("templates.import.file") },
        ]}
        value={source}
        onValueChange={(next) => {
          setSource(next);
          onValueChange(undefined);
        }}
      />
      {source === "modrinth" ? (
        <ModrinthPicker profile={profile} onValueChange={onValueChange} />
      ) : (
        <FilePicker
          file={value?.from === "file" ? value.file : undefined}
          onValueChange={onValueChange}
        />
      )}
    </div>
  );
}

function ModrinthPicker({
  profile,
  onValueChange,
}: Omit<PackPickerProps, "value">) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const [query, setQuery] = useState("");
  const [pack, setPack] = useState<ModrinthPack>();
  const packs = useModrinthPacks(
    useDebounced(query.trim(), TYPING_PAUSE_MS),
    profile,
  );
  const failure = loadFailure(packs);

  if (pack !== undefined)
    return (
      <>
        <div className="flex items-center gap-3 rounded-control border border-border bg-surface-2 py-2 pr-2 pl-3">
          <PackLines pack={pack} />
          <Button
            size="sm"
            onClick={() => {
              setPack(undefined);
              onValueChange(undefined);
            }}
          >
            {t("templates.import.change")}
          </Button>
        </div>
        <ReleaseField
          pack={pack}
          profile={profile}
          onValueChange={onValueChange}
        />
      </>
    );
  return (
    <>
      <Field
        label={t("templates.import.search")}
        hint={t("templates.import.searchHint", { profile: profile.id })}
      >
        {(control) => (
          <Input
            {...control}
            type="search"
            autoComplete="off"
            value={query}
            onChange={(event) => setQuery(event.target.value)}
          />
        )}
      </Field>
      {failure !== undefined ? (
        <LoadFailed failure={failure} />
      ) : packs.data?.length === 0 ? (
        <p className="text-small text-text-3">
          {t("templates.import.noPacks", { profile: profile.id })}
        </p>
      ) : (
        <Loading when={packs.data === undefined}>
          <ul
            aria-label={t("templates.import.packs")}
            className="-mx-2 flex h-72 flex-col overflow-y-auto"
          >
            {(packs.data ?? PLACEHOLDER_PACKS).map((match) => (
              <li key={match.project_id}>
                <button
                  type="button"
                  onClick={() => setPack(match)}
                  className="flex w-full cursor-pointer items-center gap-3 rounded-control px-2 py-2 text-left hover:bg-surface-2"
                >
                  <PackLines pack={match} />
                  <Value className="shrink-0 text-meta text-text-3 tabular-nums">
                    {t("templates.import.downloads", {
                      count: match.downloads,
                      formatted: format.compact(match.downloads),
                    })}
                  </Value>
                </button>
              </li>
            ))}
          </ul>
        </Loading>
      )}
    </>
  );
}

function PackLines({ pack }: { pack: ModrinthPack }) {
  return (
    <>
      <Package
        aria-hidden="true"
        size={16}
        strokeWidth={1.75}
        className="shrink-0 text-text-3"
      />
      <span className="flex min-w-0 flex-1 flex-col">
        <Value className="truncate font-label">{pack.title}</Value>
        <Value className="truncate text-meta text-text-3">
          {pack.description}
        </Value>
      </span>
    </>
  );
}

/** The pack's releases that fit; the newest is chosen until another one is. */
function ReleaseField({
  pack,
  profile,
  onValueChange,
}: Omit<PackPickerProps, "value"> & { pack: ModrinthPack }) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const releases = useModrinthReleases(pack.project_id, profile);
  const [chosen, setChosen] = useState<string>();
  const failure = loadFailure(releases);
  const release =
    releases.data?.find(({ id }) => id === chosen) ?? releases.data?.[0];

  // The newest release arrives after the pack was picked, so it is told from here.
  useEffect(() => {
    if (release === undefined) return;
    onValueChange({
      from: "modrinth",
      versionId: release.id,
      name: `${pack.title} ${release.version_number}`,
    });
  }, [release, pack.title, onValueChange]);

  if (failure !== undefined) return <LoadFailed failure={failure} />;
  if (releases.data?.length === 0)
    return (
      <p className="text-small text-text-3">
        {t("templates.import.noReleases", { profile: profile.id })}
      </p>
    );
  return (
    <Loading when={releases.data === undefined}>
      <Field label={t("templates.import.release")}>
        {(control) => (
          <Select
            {...control}
            options={(releases.data ?? []).map((option) => ({
              value: option.id,
              label: option.version_number,
              hint: format.date(new Date(option.date_published)),
            }))}
            value={release?.id}
            onValueChange={setChosen}
          />
        )}
      </Field>
    </Loading>
  );
}

function FilePicker({
  file,
  onValueChange,
}: {
  file: File | undefined;
  onValueChange: PackPickerProps["onValueChange"];
}) {
  const { t } = useTranslation("web");
  const format = useFormat();
  const input = useRef<HTMLInputElement>(null);
  const [refused, setRefused] = useState<string>();
  const pick = (event: ChangeEvent<HTMLInputElement>) => {
    const picked = event.target.files?.[0];
    event.target.value = "";
    if (picked === undefined) return;
    const fits = isPackFile(picked);
    setRefused(fits ? undefined : picked.name);
    // A wrong pick keeps the file chosen before it.
    if (fits) onValueChange({ from: "file", file: picked });
  };
  return (
    <Field
      label={t("templates.import.packFile")}
      hint={t("templates.import.fileHint")}
      error={
        refused === undefined
          ? undefined
          : t("templates.import.fileRefused", { name: refused })
      }
    >
      {(control) => (
        <div className="flex items-center gap-3">
          <input
            ref={input}
            type="file"
            accept={PACK_FILES}
            hidden
            onChange={pick}
          />
          <Button
            {...control}
            icon={FileArchive}
            onClick={() => input.current?.click()}
          >
            {file === undefined
              ? t("templates.import.choose")
              : t("templates.import.chooseOther")}
          </Button>
          {file === undefined ? null : (
            <span className="min-w-0 flex-1 truncate">
              {file.name}{" "}
              <span className="text-meta text-text-3">
                {format.bytes(file.size)}
              </span>
            </span>
          )}
        </div>
      )}
    </Field>
  );
}
