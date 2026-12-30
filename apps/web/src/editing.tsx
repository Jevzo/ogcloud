import {
  ActionBar,
  Button,
  focusFirstInvalid,
  inlineItems,
  type MenuGroup,
  MoreMenu,
  Note,
  PageHeader,
  SaveBar,
  type ToastOptions,
  useClearToast,
  useToast,
  Value,
} from "@ogcloud/ui";
import { type StandardSchemaV1, useStore } from "@tanstack/react-form";
import {
  type QueryClient,
  type QueryKey,
  useQueryClient,
} from "@tanstack/react-query";
import { Lock } from "lucide-react";
import { type FormEvent, type ReactNode, useId } from "react";
import { useTranslation } from "react-i18next";
import type { Deletion } from "./delete-action.tsx";
import { type SendOptions, useFailureToast, useSend } from "./errors.ts";
import {
  countChanges,
  type SettingsFormOptions,
  useAppForm,
  useSettingsForm,
  type Versioned,
  type VersionedSettings,
} from "./form.tsx";
import { HttpStatus, statusOf } from "./http.ts";
import { LeaveGuard } from "./leave-guard.tsx";
import { PageColumns } from "./page-columns.tsx";
import { invalidatePaths, refreshAudit } from "./queries.ts";

interface EditGuardProps {
  changes: number;
  saving: boolean;
  onDiscard: () => void;
}

/** An in-place editor's save bar, and a question before leaving with unsaved changes (D-0210). */
function EditGuard({ changes, saving, onDiscard }: EditGuardProps) {
  return (
    <>
      <SaveBar changes={changes} saving={saving} onDiscard={onDiscard} />
      <UnsavedGuard changes={changes} />
    </>
  );
}

/** Asks before leaving with changes that nobody saved. */
export function UnsavedGuard({ changes }: Pick<EditGuardProps, "changes">) {
  const { t } = useTranslation("web");
  return (
    <LeaveGuard
      when={() => changes > 0}
      title={t("editing.leaveTitle")}
      description={t("editing.leaveDescription", { count: changes })}
      confirmLabel={t("editing.leave")}
    />
  );
}

/** What to say after a save where "Saved" is not all, such as what has to follow. */
type SaidOnSave<V> = (
  saved: V,
  base: V,
) => Omit<ToastOptions, "about"> | undefined;

interface SaveOutcome<V> {
  onSending: () => void;
  onSaved: (saved: { data: V }, base?: V) => void;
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
function useSaveFailure<V extends Versioned>(
  about: string,
  readLatest: () => Promise<V | undefined>,
): SaveOutcome<V>["onFailed"] {
  const { t } = useTranslation("web");
  const toast = useToast();
  const failed = useFailureToast();
  return async (error, base, showLatest) => {
    const latest =
      statusOf(error) === HttpStatus.CONFLICT ? await readLatest() : undefined;
    if (latest === undefined || latest.version === base.version) {
      failed(error, { about });
      return;
    }
    toast({
      about,
      ofPage: true,
      message: t("editing.stale"),
      tone: "warning",
      action: {
        label: t("actions.reload"),
        onPress: () => showLatest(latest),
      },
    });
  };
}

/** The outcomes of a save whose subject the page reads under `queryKey`; `find` picks it out of what was read. */
function useSaveOutcome<D, V extends Versioned>(
  queryKey: QueryKey,
  find: (data: D) => V | undefined,
  keep: (client: QueryClient, saved: { data: V }) => void,
  said?: SaidOnSave<V>,
): SaveOutcome<V> {
  const { t } = useTranslation("web");
  const toast = useToast();
  const clear = useClearToast();
  const client = useQueryClient();
  // One message about saving at a time: what went wrong goes once it is tried again (D-0379).
  const about = useId();
  const onFailed = useSaveFailure<V>(about, async () => {
    await client.invalidateQueries({ queryKey });
    const read = client.getQueryData<{ data: D }>(queryKey);
    return read === undefined ? undefined : find(read.data);
  });
  return {
    onSending: () => clear(about),
    onSaved: (saved, base) => {
      keep(client, saved);
      refreshAudit(client);
      toast({
        about,
        message: t("editing.saved"),
        ...(base && said?.(saved.data, base)),
      });
    },
    onFailed,
  };
}

/** A detail page's save outcomes: it shows the API's answer at once, and what is read under `listPath` reads again. */
export function useDetailSave<V extends Versioned>(
  queryKey: QueryKey,
  listPath: string,
  said?: SaidOnSave<V>,
): SaveOutcome<V> {
  return useSaveOutcome<V, V>(
    queryKey,
    (view) => view,
    (client, saved) => {
      // An answer still on its way was read before the save, and would bring the old values back.
      void client.cancelQueries({ queryKey }).then(() => {
        client.setQueryData(queryKey, saved);
        void invalidatePaths(client, [listPath]);
      });
    },
    said,
  );
}

const settingsField = <S,>(view: { settings: S }): S => view.settings;

interface RecordFormOptions<V extends VersionedSettings<S>, S extends object>
  extends Pick<SettingsFormOptions<V, S, { data: V }>, "view" | "schema"> {
  /** Sends the request's body: the settings with the version they are based on. */
  save: (body: VersionedSettings<S>, base: V) => Promise<{ data: V }>;
  /** What the page reads the record under. */
  queryKey: QueryKey;
  /** What else shows it, which is read again after a save. */
  listPath: string;
  said?: SaidOnSave<V>;
}

/** The in-place editor of a record's page: {@link useSettingsForm} with the outcomes of {@link useDetailSave}. */
export function useRecordForm<
  V extends VersionedSettings<S>,
  S extends object,
>({ save, queryKey, listPath, said, ...options }: RecordFormOptions<V, S>) {
  const outcome = useDetailSave<V>(queryKey, listPath, said);
  return useSettingsForm<V, S, { data: V }>({
    ...options,
    ...outcome,
    settingsOf: settingsField,
    save: (settings, base) => save({ settings, version: base.version }, base),
  });
}

/** The save outcomes of a page that finds its subject in a list: the list reads again either way. */
export function useListSave<V extends Versioned>(
  queryKey: QueryKey,
  isSubject: (candidate: V) => boolean,
): SaveOutcome<V> {
  return useSaveOutcome<V[], V>(
    queryKey,
    (list) => list.find(isSubject),
    (client) => void client.invalidateQueries({ queryKey }),
  );
}

/** An editor or create page: its header over the form and side panel, at the full width (D-0235). */
export function EditorPage({ children }: { children: ReactNode }) {
  return <div className="flex flex-col gap-6">{children}</div>;
}

interface PageForm {
  handleSubmit: () => Promise<void>;
  reset: () => void;
  state: { isValid: boolean; isSubmitting: boolean };
}

/** A page form's submit, once at a time. A field that keeps it from going out gets the focus, so it is seen. */
function submitOnce(form: Omit<PageForm, "reset">) {
  return (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (form.state.isSubmitting) return;
    const element = event.currentTarget;
    void form.handleSubmit().then(() => {
      // The marks are drawn first.
      if (!form.state.isValid)
        requestAnimationFrame(() => focusFirstInvalid(element));
    });
  };
}

interface EditorFormProps {
  form: PageForm;
  canWrite: boolean;
  /** Why it cannot be changed, where that is not the caller's role alone. */
  readOnlyNote?: string | undefined;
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
  readOnlyNote,
  changes,
  saving,
  aside,
  children,
}: EditorFormProps) {
  const { t } = useTranslation("web");
  const save = submitOnce(form);
  return (
    <PageColumns sticky aside={aside}>
      <form
        noValidate
        className="flex min-w-0 flex-col gap-6"
        // Enter in a field sends the form too, also with nothing to save.
        onSubmit={(event) =>
          changes === 0 ? event.preventDefault() : save(event)
        }
      >
        {canWrite ? null : (
          <Note tone="info" icon={Lock}>
            {readOnlyNote ?? t("editing.readOnly")}
          </Note>
        )}
        <fieldset
          disabled={!canWrite}
          data-readonly={canWrite ? undefined : ""}
          className="m-0 flex min-w-0 flex-col gap-6 border-0 p-0"
        >
          {children}
        </fieldset>
        {canWrite ? (
          <EditGuard
            changes={changes}
            saving={saving}
            onDiscard={() => form.reset()}
          />
        ) : null}
      </form>
    </PageColumns>
  );
}

interface RecordEditorProps<T> extends EditorFormProps {
  title: string;
  /** The record's state beside its name, as in its list's drawer. */
  badges?: ReactNode;
  record: T;
  /** What else can be done with it, as in its list: `inline` entries are buttons here, the others in the ⋯ menu. */
  actions?: readonly MenuGroup[];
  /** Its deletion, last in the menu; none for a record that has to stay. */
  remove?: Deletion<T> | undefined;
}

/** The page of a record that is edited in place: its header and its form with the side panel. */
export function RecordEditor<T>({
  title,
  badges,
  record,
  actions = [],
  remove,
  ...form
}: RecordEditorProps<T>) {
  return (
    <EditorPage>
      <PageHeader
        title={<Value>{title}</Value>}
        badges={badges}
        actions={
          <>
            <MoreMenu
              groups={[
                ...actions.map((group) =>
                  group.filter(({ inline }) => inline !== true),
                ),
                ...(form.canWrite && remove !== undefined
                  ? [[remove.itemFor(record)]]
                  : []),
              ]}
            />
            {inlineItems(actions).map(({ label, icon, onSelect }) => (
              <Button key={label} icon={icon} onClick={onSelect}>
                {label}
              </Button>
            ))}
          </>
        }
      />
      <EditorForm {...form} />
      {remove?.dialog}
    </EditorPage>
  );
}

interface CreateFormOptions<S extends object, A> {
  /** What the page starts with. */
  empty: S;
  schema: StandardSchemaV1<{ settings: S }>;
  create: (settings: S) => Promise<A>;
  /** The list it goes into, which is read again. */
  listPath: string;
  /** The toast once it exists, by its name where it has one. */
  done: NonNullable<SendOptions<S, A>["done"]>;
  /** Opens its page, without a question about what was just sent. */
  onCreated: (answer: A) => void;
}

/** The form of a page that creates a record out of its settings. */
export function useCreateForm<S extends object, A>({
  empty,
  schema,
  create,
  listPath,
  done,
  onCreated,
}: CreateFormOptions<S, A>) {
  const client = useQueryClient();
  const send = useSend(
    (settings: S) =>
      create(settings).finally(() => invalidatePaths(client, [listPath])),
    { done, onDone: onCreated },
  );
  const form = useAppForm({
    defaultValues: { settings: empty },
    validators: { onChange: schema },
    // As in useSettingsForm: creating waits for a text check that is still running.
    canSubmitWhenInvalid: true,
    onSubmit: async ({ value }) => {
      await send(value.settings);
    },
  });
  const submitting = useStore(form.store, (state) => state.isSubmitting);
  return {
    form,
    submitting,
    filled: () => countChanges(empty, form.state.values.settings) > 0,
  };
}

interface CreatePageProps {
  title: string;
  form: Omit<PageForm, "reset">;
  /** Whether something would be lost, asked as somebody is about to leave. */
  filled: () => boolean;
  submitting: boolean;
  submitLabel: string;
  onCancel: () => void;
  /** Beside the form, such as a preview. */
  aside: ReactNode;
  children: ReactNode;
}

/**
 * A page that creates something: its form and side panel, a question before what is filled in gets lost (D-0332), and
 * the actions in a footer that sticks to the bottom like the save bar, the creating one last (D-0210, D-0231).
 */
export function CreatePage({
  title,
  form,
  filled,
  submitting,
  submitLabel,
  onCancel,
  aside,
  children,
}: CreatePageProps) {
  const { t } = useTranslation("web");
  return (
    <EditorPage>
      <PageHeader title={title} />
      <LeaveGuard
        when={filled}
        title={t("editing.createLeaveTitle")}
        description={t("editing.createLeaveDescription")}
        confirmLabel={t("editing.createLeave")}
      />
      <form noValidate onSubmit={submitOnce(form)}>
        <PageColumns sticky aside={aside}>
          {children}
          <ActionBar>
            <Button kind="secondary" onClick={onCancel}>
              {t("actions.cancel")}
            </Button>
            <Button kind="primary" type="submit" loading={submitting}>
              {submitLabel}
            </Button>
          </ActionBar>
        </PageColumns>
      </form>
    </EditorPage>
  );
}
