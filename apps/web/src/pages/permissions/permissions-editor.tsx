import { permissionNodes } from "@ogcloud/i18n";
import {
  Button,
  CheckedFields,
  Combobox,
  FieldProblem,
  Input,
  useCheck,
} from "@ogcloud/ui";
import { Plus, X } from "lucide-react";
import { type KeyboardEvent, useState } from "react";
import { useTranslation } from "react-i18next";

// A `*` counts alone or as a node's last part only, as the API checks (D-0326).
const NODE = /^(\*|[^\s*]+(\.\*)?)$/;

type Nodes = Readonly<Record<string, string>>;

/** What OgCloud's own nodes allow; other plugins' are known to nobody here. */
const KNOWN = new Map<string, string>(
  permissionNodes.map(({ value, doc }) => [value, doc]),
);
const known = (node: string) => KNOWN.get(node.trim().toLowerCase());

const EVERYTHING = "*";
/** What the add row suggests: everything at once comes last, since Enter takes the first. */
const SUGGESTIONS = permissionNodes
  .toSorted(
    (a, b) => Number(a.value === EVERYTHING) - Number(b.value === EVERYTHING),
  )
  .map(({ value, doc }) => ({
    value: value as string,
    label: value,
    detail: doc,
  }));

/** The first of [nodes] that the API would refuse. */
export function invalidNode(nodes: Nodes): string | undefined {
  return Object.keys(nodes).find((node) => !NODE.test(node));
}

/** The entry of a node that is there already, however it was typed: capitals make no other node (D-0326). */
const entryOf = (granted: Nodes, node: string) =>
  Object.entries(granted).find(
    ([candidate]) => candidate.toLowerCase() === node.trim().toLowerCase(),
  );

/**
 * [granted] with what the add row holds; a node that is there keeps its note unless a new one was typed.
 */
function withTyped(granted: Nodes, node: string, note: string): Nodes {
  const typed = node.trim();
  if (typed === "") return granted;
  const [key, noted] = entryOf(granted, typed) ?? [typed, ""];
  return { ...granted, [key]: note.trim() || noted };
}

interface AddRow {
  node: string;
  note: string;
  granted: Nodes;
  /** The value made of the three above. */
  written: Nodes;
}

interface PermissionsEditorProps {
  value: Nodes;
  onChange: (value: Nodes) => void;
  disabled: boolean;
}

/**
 * The nodes a rank grants, each with a note on why; added and removed in place. What stands in the add row
 * is part of the value at once, so whoever saves without pressing Add has added it too.
 */
export function PermissionsEditor({
  value,
  onChange,
  disabled,
}: PermissionsEditorProps) {
  const { t } = useTranslation("web");
  const [row, setRow] = useState<AddRow>();
  // Whatever else sets the value, such as a save or Discard, takes the typed node in or away.
  const typing = row?.written === value ? row : undefined;
  const { node, note, granted } = typing ?? {
    node: "",
    note: "",
    granted: value,
  };
  const entries = Object.entries(granted).sort(([a], [b]) =>
    a.localeCompare(b),
  );
  const invalid = invalidNode(value);

  const change = (next: Partial<Omit<AddRow, "written">>) => {
    const changed = { node, note, granted, ...next };
    const written = withTyped(changed.granted, changed.node, changed.note);
    setRow({ ...changed, written });
    onChange(written);
  };
  const check = useCheck(
    {
      node:
        invalid !== undefined
          ? t("permissions.nodes.invalid", { node: invalid })
          : node.trim() === ""
            ? t("permissions.nodes.missing")
            : undefined,
    },
    () => {
      setRow(undefined);
      // On to the next one.
      check.fields.current
        ?.querySelector<HTMLElement>("[role=combobox]")
        ?.focus();
    },
  );
  // A node brings its note along, or what it is known to allow, unless one was typed.
  const noteOf = (of: string) => entryOf(granted, of)?.[1] ?? known(of) ?? "";
  const choose = (next: string) => {
    check.reset();
    change({
      node: next,
      note: note.trim() === "" || note === noteOf(node) ? noteOf(next) : note,
    });
  };
  // Enter adds too; the editor sits inside the page's form, so it must not submit it.
  const onEnter = (event: KeyboardEvent) => {
    if (event.key !== "Enter") return;
    event.preventDefault();
    check.submit();
  };
  const remove = (key: string) =>
    change({
      granted: Object.fromEntries(
        entries.filter(([candidate]) => candidate !== key),
      ),
    });
  const describe = (key: string, text: string) =>
    change({ granted: { ...granted, [key]: text } });

  // A node that cannot be is marked at once, a missing one only when it was to be added.
  const problem =
    invalid === undefined
      ? check.marked.node
      : t("permissions.nodes.invalid", { node: invalid });

  // One grid for the granted rows and the add row, so their columns line up whatever the Add button's width.
  return (
    <div className="grid grid-cols-[minmax(0,1.2fr)_minmax(0,1fr)_auto] items-center gap-x-2 gap-y-2">
      {entries.length === 0 ? (
        <p className="col-span-full text-small text-text-3">
          {t("permissions.nodes.none")}
        </p>
      ) : (
        <ul className="col-span-full grid grid-cols-subgrid gap-y-1.5">
          {entries.map(([key, text]) => (
            <li
              key={key}
              className="col-span-full grid grid-cols-subgrid items-center"
            >
              {/* An input's border and padding, so the node starts where the inputs' text does. */}
              <span className="truncate border border-transparent px-2.5 font-mono text-mono">
                {key}
              </span>
              <Input
                aria-label={t("permissions.nodes.noteFor", { node: key })}
                placeholder={known(key) ?? t("permissions.nodes.note")}
                value={text}
                disabled={disabled}
                onChange={(event) => describe(key, event.target.value)}
              />
              {disabled ? null : (
                <Button
                  kind="ghost"
                  icon={X}
                  iconOnly
                  onClick={() => remove(key)}
                  className="justify-self-end"
                >
                  {t("permissions.nodes.remove", { node: key })}
                </Button>
              )}
            </li>
          ))}
        </ul>
      )}
      {disabled ? null : (
        // A form row: its labels above the fields, the button on their line (D-0231).
        <div className="col-span-full grid grid-cols-subgrid items-end gap-y-1.5 border-border-subtle border-t pt-3">
          <span className="font-label">{t("permissions.nodes.node")}</span>
          <span className="col-span-2 font-label">
            {t("permissions.nodes.note")}
          </span>
          <CheckedFields check={check}>
            <Combobox
              mono
              allowOther
              aria-label={t("permissions.nodes.node")}
              aria-invalid={problem === undefined ? undefined : true}
              placeholder={t("permissions.nodes.choose")}
              // Those it has stay in the list, or a search for one would offer another in its place.
              options={SUGGESTIONS.map((suggestion) => ({
                ...suggestion,
                hint:
                  entryOf(granted, suggestion.value) &&
                  t("permissions.nodes.granted"),
              }))}
              value={node}
              onValueChange={choose}
            />
            <Input
              aria-label={t("permissions.nodes.note")}
              placeholder={t("permissions.nodes.note")}
              value={note}
              onChange={(event) => change({ note: event.target.value })}
              onKeyDown={onEnter}
            />
            <Button icon={Plus} onClick={check.submit}>
              {t("permissions.nodes.add")}
            </Button>
          </CheckedFields>
          {problem === undefined ? null : (
            <div className="col-span-full">
              <FieldProblem>{problem}</FieldProblem>
            </div>
          )}
          <p className="col-span-full text-small text-text-3">
            {t("permissions.nodes.hint")}
          </p>
        </div>
      )}
    </div>
  );
}
