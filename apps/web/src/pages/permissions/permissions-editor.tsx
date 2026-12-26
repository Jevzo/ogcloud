import { Button, FieldProblem, Input } from "@ogcloud/ui";
import { Plus, X } from "lucide-react";
import { type KeyboardEvent, useState } from "react";
import { useTranslation } from "react-i18next";

// A `*` counts alone or as a node's last part only, as the API checks (D-0326).
const NODE = /^(\*|[^\s*]+(\.\*)?)$/;

type Nodes = Readonly<Record<string, string>>;

/** The first of [nodes] that the API would refuse. */
export function invalidNode(nodes: Nodes): string | undefined {
  return Object.keys(nodes).find((node) => !NODE.test(node));
}

/**
 * [granted] with what the add row holds. Capitals make no other node (D-0326), and a node that is there keeps its note
 * unless a new one was typed.
 */
function withTyped(granted: Nodes, node: string, note: string): Nodes {
  const typed = node.trim();
  if (typed === "") return granted;
  const [key, noted] = Object.entries(granted).find(
    ([candidate]) => candidate.toLowerCase() === typed.toLowerCase(),
  ) ?? [typed, ""];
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
 * The nodes a permission group grants, each with a note on why; added and removed in place. What stands in the add row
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
  const typed = node.trim();
  const valid = NODE.test(typed);
  const invalid = invalidNode(value);

  const change = (next: Partial<Omit<AddRow, "written">>) => {
    const changed = { node, note, granted, ...next };
    const written = withTyped(changed.granted, changed.node, changed.note);
    setRow({ ...changed, written });
    onChange(written);
  };
  const add = () => {
    if (valid) setRow(undefined);
  };
  // Enter adds too; the editor sits inside the page's form, so it must not submit it.
  const onEnter = (event: KeyboardEvent) => {
    if (event.key !== "Enter") return;
    event.preventDefault();
    add();
  };
  const remove = (key: string) =>
    change({
      granted: Object.fromEntries(
        entries.filter(([candidate]) => candidate !== key),
      ),
    });
  const describe = (key: string, text: string) =>
    change({ granted: { ...granted, [key]: text } });

  // One grid for the granted rows and the add row, so their columns line up whatever the Add button's width.
  return (
    <div className="grid grid-cols-[minmax(0,1fr)_minmax(0,1.2fr)_auto] items-center gap-x-2 gap-y-2">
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
                placeholder={t("permissions.nodes.note")}
                value={text}
                disabled={disabled}
                onChange={(event) => describe(key, event.target.value)}
              />
              <Button
                kind="ghost"
                icon={X}
                iconOnly
                disabled={disabled}
                onClick={() => remove(key)}
                className="justify-self-end"
              >
                {t("permissions.nodes.remove", { node: key })}
              </Button>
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
          <Input
            mono
            aria-label={t("permissions.nodes.node")}
            placeholder="lobby.fly"
            value={node}
            aria-invalid={typed === "" || valid ? undefined : true}
            onChange={(event) => change({ node: event.target.value })}
            onKeyDown={onEnter}
          />
          <Input
            aria-label={t("permissions.nodes.note")}
            placeholder={t("permissions.nodes.note")}
            value={note}
            onChange={(event) => change({ note: event.target.value })}
            onKeyDown={onEnter}
          />
          <Button icon={Plus} onClick={add} disabled={!valid}>
            {t("permissions.nodes.add")}
          </Button>
          {invalid === undefined ? null : (
            <div className="col-span-full">
              <FieldProblem>
                {t("permissions.nodes.invalid", { node: invalid })}
              </FieldProblem>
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
