import type { ModeratorView } from "@ogcloud/api-client";
import {
  Button,
  Card,
  CheckedField,
  CheckedForm,
  ConfirmDialog,
  Loading,
  type TableFailure,
  Textarea,
  useCheck,
  useToast,
} from "@ogcloud/ui";
import { X } from "lucide-react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { Ago } from "../../ago.tsx";
import { UnsavedGuard } from "../../editing.tsx";
import { useConfirmFailure, useFailureToast } from "../../errors.ts";
import { LoadFailed } from "../../load-failed.tsx";
import { usePendingAction } from "../../pending-action.ts";
import { useMayDelete } from "../../permissions.ts";
import { useModeratorName } from "./punishment-look.tsx";

/** What a moderator wrote for the others. */
interface TeamText {
  id: string;
  text: string;
  writtenBy: ModeratorView;
  writtenAt: string;
}

/** Notes about a player or comments on a case; their texts in the catalog go by this name. */
type Area = "notes" | "comments";

interface TeamTextsProps {
  area: Area;
  /** The newest first. */
  texts: readonly TeamText[];
  loading: boolean;
  failure?: TableFailure | undefined;
  /** For those who may write here, and delete what they wrote. */
  edit?:
    | {
        longest: number;
        add: (text: string) => Promise<unknown>;
        remove: (id: string) => Promise<unknown>;
      }
    | undefined;
}

/** What the team wrote for each other, which no player ever sees (D-0363). */
export function TeamTexts({
  area,
  texts,
  loading,
  failure,
  edit,
}: TeamTextsProps) {
  const { t } = useTranslation("web");
  const toast = useToast();
  const keepOpen = useConfirmFailure();
  const mayDelete = useMayDelete();
  const pending = usePendingAction<"delete", TeamText>();
  return (
    <Card title={t(`${area}.title`)}>
      <div className="flex flex-col gap-4">
        {edit === undefined ? null : (
          <NewText area={area} longest={edit.longest} add={edit.add} />
        )}
        {failure !== undefined && loading ? (
          <LoadFailed failure={failure} />
        ) : texts.length === 0 ? (
          <p className="text-small text-text-3">{t(`${area}.none`)}</p>
        ) : (
          <Loading when={loading}>
            <ul className="flex flex-col gap-3">
              {texts.map((text) => (
                <TextItem
                  key={text.id}
                  area={area}
                  text={text}
                  onDelete={
                    edit !== undefined && mayDelete(text.writtenBy)
                      ? () => pending.open("delete", text)
                      : undefined
                  }
                />
              ))}
            </ul>
          </Loading>
        )}
      </div>
      <ConfirmDialog
        open={pending.isOpen("delete")}
        onOpenChange={pending.onOpenChange}
        danger
        title={t(`${area}.delete.title`)}
        description={t(`${area}.delete.description`)}
        confirmLabel={t(`${area}.delete.action`)}
        onConfirm={() =>
          pending.target === undefined
            ? undefined
            : edit
                ?.remove(pending.target.id)
                .then(
                  () => toast({ message: t(`${area}.delete.done`) }),
                  keepOpen,
                )
        }
      />
    </Card>
  );
}

function NewText({
  area,
  longest,
  add,
}: { area: Area } & Pick<
  NonNullable<TeamTextsProps["edit"]>,
  "longest" | "add"
>) {
  const { t } = useTranslation("web");
  const failed = useFailureToast();
  const [text, setText] = useState("");
  const [sending, setSending] = useState(false);
  const check = useCheck(
    { text: text.trim() === "" ? t(`${area}.empty`) : undefined },
    () => {
      setSending(true);
      add(text.trim())
        // What was typed meanwhile is the next one.
        .then(() => setText((now) => (now === text ? "" : now)), failed)
        .finally(() => setSending(false));
    },
  );
  return (
    <CheckedForm check={check} className="flex flex-col gap-2">
      <CheckedField
        name="text"
        label={t(`${area}.new`)}
        hint={t(`${area}.hint`)}
      >
        {(control) => (
          <Textarea
            {...control}
            maxLength={longest}
            value={text}
            onChange={(event) => setText(event.target.value)}
          />
        )}
      </CheckedField>
      <UnsavedGuard changes={text.trim() === "" ? 0 : 1} />
      <Button type="submit" className="self-end" loading={sending}>
        {t(`${area}.add`)}
      </Button>
    </CheckedForm>
  );
}

function TextItem({
  area,
  text,
  onDelete,
}: {
  area: Area;
  text: TeamText;
  onDelete: (() => void) | undefined;
}) {
  const { t } = useTranslation("web");
  const moderatorName = useModeratorName();
  return (
    <li className="flex items-start gap-2 border-border-subtle border-t pt-3">
      <div className="flex min-w-0 flex-1 flex-col items-start gap-0.5">
        <p data-skeleton="" className="whitespace-pre-wrap wrap-anywhere">
          {text.text}
        </p>
        <span className="text-meta text-text-3">
          <span data-skeleton="">{moderatorName(text.writtenBy)}</span>
          {", "}
          <Ago at={text.writtenAt} className="" />
        </span>
      </div>
      {onDelete === undefined ? null : (
        <Button kind="ghost" size="sm" icon={X} iconOnly onClick={onDelete}>
          {t(`${area}.delete.action`)}
        </Button>
      )}
    </li>
  );
}
