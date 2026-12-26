import { Button, Input } from "@ogcloud/ui";
import { Plus, X } from "lucide-react";
import { type KeyboardEvent, useState } from "react";
import { useTranslation } from "react-i18next";

// A `*` counts alone or as a node's last part only, as the API checks (D-0326).
const NODE = /^(\*|[^\s*]+(\.\*)?)$/;

interface PermissionsEditorProps {
  value: Readonly<Record<string, string>>;
  onChange: (value: Record<string, string>) => void;
  disabled: boolean;
}

/** The nodes a permission group grants, each with a note on why; added and removed in place. */
export function PermissionsEditor({
  value,
  onChange,
  disabled,
}: PermissionsEditorProps) {
  const { t } = useTranslation("web");
  const [node, setNode] = useState("");
  const [note, setNote] = useState("");
  const entries = Object.entries(value).sort(([a], [b]) => a.localeCompare(b));
  const typed = node.trim();
  const valid = NODE.test(typed);

  const add = () => {
    if (!valid) return;
    // Capitals make no other node (D-0326), and a node that is there keeps its note unless a new one was typed.
    const [granted, noted] = entries.find(
      ([key]) => key.toLowerCase() === typed.toLowerCase(),
    ) ?? [typed, ""];
    onChange({ ...value, [granted]: note.trim() || noted });
    setNode("");
    setNote("");
  };
  // Enter adds too; the editor sits inside the page's form, so it must not submit it.
  const onEnter = (event: KeyboardEvent) => {
    if (event.key !== "Enter") return;
    event.preventDefault();
    add();
  };
  const remove = (key: string) =>
    onChange(
      Object.fromEntries(entries.filter(([candidate]) => candidate !== key)),
    );
  const describe = (key: string, text: string) =>
    onChange({ ...value, [key]: text });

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
        // A form row: its labels above the fields, the button on their line (D-0231). Whoever goes on without the button,
        // such as to Save, has added what they typed too.
        <fieldset
          aria-label={t("permissions.nodes.add")}
          onBlur={(event) => {
            // Another window takes the focus too, but nobody is done typing then.
            if (
              document.hasFocus() &&
              !event.currentTarget.contains(event.relatedTarget)
            )
              add();
          }}
          // A fieldset cannot take the columns of the list above itself.
          className="contents"
        >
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
              onChange={(event) => setNode(event.target.value)}
              onKeyDown={onEnter}
            />
            <Input
              aria-label={t("permissions.nodes.note")}
              placeholder={t("permissions.nodes.note")}
              value={note}
              onChange={(event) => setNote(event.target.value)}
              onKeyDown={onEnter}
            />
            <Button icon={Plus} onClick={add} disabled={!valid}>
              {t("permissions.nodes.add")}
            </Button>
            <p className="col-span-full text-small text-text-3">
              {t("permissions.nodes.hint")}
            </p>
          </div>
        </fieldset>
      )}
    </div>
  );
}
