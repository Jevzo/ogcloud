import { Button, ConfirmDialog, SaveBar, useToast } from "@ogcloud/ui";
import {
  type QueryClient,
  type QueryKey,
  useQueryClient,
} from "@tanstack/react-query";
import { useBlocker } from "@tanstack/react-router";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { useFailureToast } from "./errors.ts";
import { versionOf } from "./form.tsx";
import { HttpStatus, statusOf } from "./http.ts";

interface EditGuardProps {
  changes: number;
  saving: boolean;
  onDiscard: () => void;
  onSave: () => void;
}

/** An in-place editor's save bar, and a question before leaving with unsaved changes (D-0210). */
export function EditGuard({
  changes,
  saving,
  onDiscard,
  onSave,
}: EditGuardProps) {
  const { t } = useTranslation("web");
  const blocker = useBlocker({
    shouldBlockFn: () => changes > 0,
    enableBeforeUnload: () => changes > 0,
    withResolver: true,
  });
  return (
    <>
      <SaveBar
        changes={changes}
        saving={saving}
        onDiscard={onDiscard}
        onSave={onSave}
      />
      <ConfirmDialog
        open={blocker.status === "blocked"}
        onOpenChange={(open) => (open ? undefined : blocker.reset?.())}
        title={t("editing.leaveTitle")}
        description={t("editing.leaveDescription", { count: changes })}
        confirmLabel={t("editing.leave")}
        onConfirm={() => blocker.proceed?.()}
      />
    </>
  );
}

interface SaveOutcome<V> {
  onSaved: (saved: { data: V }) => void;
  onFailed: (
    error: unknown,
    base: V,
    showLatest: (latest: V) => void,
  ) => Promise<void>;
}

/**
 * Says a save failed, in the API's words. Only when `readLatest` finds a newer version than the edits' was the save
 * stale (409, D-0069): then it offers a reload that shows the newer state, keeping nothing of the edits silently
 * (D-0210). The API answers 409 for other conflicts too, such as a name already taken.
 */
function useSaveFailure<V extends object>(
  readLatest: () => Promise<V | undefined>,
): SaveOutcome<V>["onFailed"] {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
  return async (error, base, showLatest) => {
    const latest =
      statusOf(error) === HttpStatus.CONFLICT ? await readLatest() : undefined;
    if (latest === undefined || versionOf(latest) === versionOf(base)) {
      failed(error);
      return;
    }
    toast({
      message: t("editing.stale"),
      tone: "warning",
      action: {
        label: t("editing.reload"),
        onPress: () => showLatest(latest),
      },
    });
  };
}

/** The outcomes of a save whose subject the page reads under `queryKey`; `find` picks it out of what was read. */
function useSaveOutcome<D, V extends object>(
  queryKey: QueryKey,
  find: (data: D) => V | undefined,
  keep: (client: QueryClient, saved: { data: V }) => void,
): SaveOutcome<V> {
  const { t } = useTranslation("web");
  const toast = useToast();
  const client = useQueryClient();
  const onFailed = useSaveFailure<V>(async () => {
    await client.invalidateQueries({ queryKey });
    const read = client.getQueryData<{ data: D }>(queryKey);
    return read === undefined ? undefined : find(read.data);
  });
  return {
    onSaved: (saved) => {
      keep(client, saved);
      toast({ message: t("editing.saved") });
    },
    onFailed,
  };
}

/** A detail page's save outcomes: it shows the API's answer at once. */
export function useDetailSave<V extends object>(
  queryKey: QueryKey,
): SaveOutcome<V> {
  return useSaveOutcome<V, V>(
    queryKey,
    (view) => view,
    (client, saved) => client.setQueryData(queryKey, saved),
  );
}

/** The save outcomes of a page that finds its subject in a list: the list reads again either way. */
export function useListSave<V extends object>(
  queryKey: QueryKey,
  isSubject: (candidate: V) => boolean,
): SaveOutcome<V> {
  return useSaveOutcome<V[], V>(
    queryKey,
    (list) => list.find(isSubject),
    (client) => void client.invalidateQueries({ queryKey }),
  );
}

/** The form and its side panel across the full width, two to one, so previews grow with the screen (D-0235). */
export const editorColumns =
  "grid grid-cols-[minmax(0,2fr)_minmax(var(--container-aside-min),1fr)] items-start gap-6";

/** The side panel stays in view below the top bar while the form scrolls. */
export const editorAside = "sticky top-18 flex min-w-0 flex-col gap-6";

/** An editor or create page: its header over the form and side panel, at the full width (D-0235). */
export function EditorPage({ children }: { children: ReactNode }) {
  return <div className="flex flex-col gap-6">{children}</div>;
}

interface EditorFormProps {
  form: { handleSubmit: () => Promise<void>; reset: () => void };
  canWrite: boolean;
  changes: number;
  saving: boolean;
  /** Beside the form on wide screens, such as live status or a preview (D-0210). */
  aside: ReactNode;
  children: ReactNode;
}

/**
 * A page's settings form with its side panel: read-only without the write permission, otherwise
 * with its save bar and leave guard.
 */
export function EditorForm({
  form,
  canWrite,
  changes,
  saving,
  aside,
  children,
}: EditorFormProps) {
  const save = () => void form.handleSubmit();
  return (
    <div className={editorColumns}>
      <form
        className="flex min-w-0 flex-col gap-6"
        onSubmit={(event) => {
          event.preventDefault();
          save();
        }}
      >
        <fieldset
          disabled={!canWrite}
          className="m-0 flex min-w-0 flex-col gap-6 border-0 p-0"
        >
          {children}
        </fieldset>
        {canWrite ? (
          <EditGuard
            changes={changes}
            saving={saving}
            onDiscard={() => form.reset()}
            onSave={save}
          />
        ) : null}
      </form>
      <div className={editorAside}>{aside}</div>
    </div>
  );
}

/**
 * A create page's actions in a footer that sticks to the bottom like the save bar, so they never sit a screen away:
 * Cancel, then the action itself, last (D-0210, D-0231).
 */
export function CreateActions({
  onCancel,
  submitLabel,
  submitting,
}: {
  onCancel: () => void;
  submitLabel: string;
  submitting: boolean;
}) {
  const { t } = useTranslation("web");
  return (
    <div className="sticky bottom-4 z-30 flex h-14 items-center justify-end gap-2 rounded-popover border border-border bg-floating px-3 shadow-popover">
      <Button kind="secondary" onClick={onCancel}>
        {t("editing.cancel")}
      </Button>
      <Button kind="primary" type="submit" loading={submitting}>
        {submitLabel}
      </Button>
    </div>
  );
}
