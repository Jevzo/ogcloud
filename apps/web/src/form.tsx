import type { TextPreviewRequestField } from "@ogcloud/api-client";
import {
  Combobox,
  Field,
  Input,
  Segmented,
  Select,
  type SelectOption,
  Switch,
  TagTextField,
} from "@ogcloud/ui";
import {
  createFormHook,
  createFormHookContexts,
  type StandardSchemaV1,
  useStore,
} from "@tanstack/react-form";
import type { TFunction } from "i18next";
import { type ReactNode, useEffect, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { z } from "zod";
import { textProblem, useTextPreview } from "./texts.ts";

// The dashboard's forms (D-0211): TanStack Form with the contract's zod schemas, drawn with the UI kit's fields.

const { fieldContext, formContext, useFieldContext } = createFormHookContexts();

export { useFieldContext };

/**
 * The field's first problem, once it was touched or the form was submitted. A field that shows its value multiplied by
 * [scale] shows the contract's bounds so too.
 */
export function useFieldError(scale = 1): string | undefined {
  const field = useFieldContext<unknown>();
  const errors = useStore(field.store, (state) => state.meta.errors);
  const touched = useStore(field.store, (state) => state.meta.isTouched);
  const submitted = useStore(
    field.form.store,
    (state) => state.submissionAttempts > 0,
  );
  const { t } = useTranslation("web");
  if (!touched && !submitted) return undefined;
  const first: unknown = errors[0];
  if (typeof first === "string") return first;
  if (typeof first !== "object" || first === null) return undefined;
  if (scale !== 1 && "maximum" in first) {
    return t("forms.atMost", { limit: String(Number(first.maximum) * scale) });
  }
  if (scale !== 1 && "minimum" in first) {
    return t("forms.atLeast", { limit: String(Number(first.minimum) * scale) });
  }
  return "message" in first ? String(first.message) : undefined;
}

interface TextFieldProps {
  label: string;
  hint?: string;
  mono?: boolean;
  placeholder?: string;
  /** Empty means none: the value becomes null, e.g. no CPU limit. */
  optional?: boolean;
}

function TextField({
  label,
  hint,
  mono = false,
  placeholder,
  optional = false,
}: TextFieldProps) {
  const field = useFieldContext<string | null | undefined>();
  return (
    <Field label={label} hint={hint} error={useFieldError()}>
      {(control) => (
        <Input
          {...control}
          mono={mono}
          placeholder={placeholder}
          value={field.state.value ?? ""}
          onBlur={field.handleBlur}
          onChange={(event) =>
            field.handleChange(
              optional && event.target.value === "" ? null : event.target.value,
            )
          }
        />
      )}
    </Field>
  );
}

interface NumberFieldProps {
  label: string;
  hint?: string;
  suffix?: ReactNode;
  /** Shown multiplied by this, e.g. 100 for a fraction edited as a percentage. */
  scale?: number;
}

// Keeps a scaled fraction such as 0.8 → 80 free of floating-point tails.
const SCALED_DIGITS = 1_000;
const KEPT_DIGITS = 1_000_000;
// What a number field takes while typing; anything else never gets into it.
const TYPED = /^-?[\d.,]*$/;
// A comma is a decimal point to whoever typed "0,5", but before three digits it may as well group thousands (D-0332).
const GROUPED = /,\d{3}(?!\d)/;

/** The number a text stands for, or NaN for one that is unfinished or unclear. */
function parsed(text: string): number {
  if (GROUPED.test(text) || !/\d/.test(text)) return Number.NaN;
  return Number(text.replace(",", "."));
}

/** What the form keeps of a typed text; dividing leaves tails, as in 80.1 / 100, which the API would refuse. */
function kept(text: string, scale: number): number {
  return Math.round((parsed(text) / scale) * KEPT_DIGITS) / KEPT_DIGITS;
}

/** A number written the way the field shows it, in the interface's English digits (D-0231). */
function shown(value: number, scale: number): string {
  return Number.isNaN(value)
    ? ""
    : String(Math.round(value * scale * SCALED_DIGITS) / SCALED_DIGITS);
}

/**
 * A number in a text field, since browsers format number fields by the system's locale (112,773 on a German system)
 * whatever the interface's language; while typing, the field keeps the text as written.
 */
function NumberField({ label, hint, suffix, scale = 1 }: NumberFieldProps) {
  const field = useFieldContext<number>();
  const { t } = useTranslation("web");
  const error = useFieldError(scale);
  const [typed, setTyped] = useState<string | null>(null);
  const value = field.state.value;
  // Whatever else sets the value, such as Discard, also replaces what was typed.
  const draft =
    typed !== null && Object.is(kept(typed, scale), value) ? typed : null;
  return (
    <Field
      label={label}
      hint={hint}
      error={
        draft !== null && GROUPED.test(draft)
          ? t("forms.grouped", { whole: draft.replaceAll(",", "") })
          : error
      }
    >
      {(control) => (
        <Input
          {...control}
          inputMode="decimal"
          suffix={suffix}
          value={draft ?? shown(value, scale)}
          onBlur={() => {
            // A text that is no number stays, beside why.
            if (!Number.isNaN(value)) setTyped(null);
            field.handleBlur();
          }}
          onChange={(event) => {
            const text = event.target.value;
            if (!TYPED.test(text)) return;
            setTyped(text);
            field.handleChange(kept(text, scale));
          }}
        />
      )}
    </Field>
  );
}

/** The options with the value that is set, which a role that may not read the others would miss. */
function withCurrent<O extends { value: string }>(
  options: readonly O[],
  value: string | undefined,
  label = value,
): readonly (O | { value: string; label: string })[] {
  return !value || !label || options.some((option) => option.value === value)
    ? options
    : [...options, { value, label }];
}

interface SelectFieldProps {
  label: string;
  hint?: string | undefined;
  options: readonly SelectOption<string>[];
  placeholder?: string;
  /** What the list says where it has none, such as which right is missing. */
  empty?: string | undefined;
  /** What stands for a value that is not among the options, where that is an id nobody can read. */
  unlisted?: string;
  disabled?: boolean;
}

function SelectField({
  label,
  hint,
  options,
  placeholder,
  empty,
  unlisted,
  disabled = false,
}: SelectFieldProps) {
  const field = useFieldContext<string>();
  return (
    <Field label={label} hint={hint} error={useFieldError()}>
      {(control) => (
        <Select
          {...control}
          options={withCurrent(options, field.state.value, unlisted)}
          placeholder={placeholder}
          empty={empty}
          disabled={disabled}
          value={field.state.value === "" ? undefined : field.state.value}
          onValueChange={field.handleChange}
        />
      )}
    </Field>
  );
}

interface SegmentedFieldProps<T extends string> {
  label: string;
  hint?: string;
  options: readonly SelectOption<T>[];
  /** For a choice that changes other fields too; it sets this one itself then. */
  onChange?: (value: T) => void;
}

/** One of a few choices, all in view. */
function SegmentedField<T extends string>({
  label,
  hint,
  options,
  onChange,
}: SegmentedFieldProps<T>) {
  const field = useFieldContext<T>();
  return (
    <Field label={label} hint={hint} error={useFieldError()}>
      {(control) => (
        <Segmented
          {...control}
          label={label}
          options={options}
          value={field.state.value}
          onValueChange={onChange ?? field.handleChange}
        />
      )}
    </Field>
  );
}

interface ComboboxFieldProps {
  label: string;
  hint?: string;
  options: readonly SelectOption<string>[];
  placeholder: string;
}

/** One value from a list too long to read through. */
function ComboboxField({
  label,
  hint,
  options,
  placeholder,
}: ComboboxFieldProps) {
  const field = useFieldContext<string>();
  return (
    <Field label={label} hint={hint} error={useFieldError()}>
      {(control) => (
        <Combobox
          {...control}
          options={withCurrent(options, field.state.value)}
          placeholder={placeholder}
          value={field.state.value}
          onValueChange={field.handleChange}
        />
      )}
    </Field>
  );
}

interface SwitchFieldProps {
  label: string;
  description?: string;
  disabled?: boolean;
}

/** An on-or-off setting with its label and what it does. */
function SwitchField({
  label,
  description,
  disabled = false,
}: SwitchFieldProps) {
  const field = useFieldContext<boolean>();
  return (
    <Switch
      label={label}
      description={description}
      disabled={disabled}
      checked={field.state.value}
      onCheckedChange={field.handleChange}
    />
  );
}

interface TagTextFormFieldProps {
  label: string;
  hint?: string;
  /** Which text it is, which decides its placeholders and checks (D-0200). */
  field: TextPreviewRequestField;
  multiline?: boolean;
}

const HEX_COLOUR = /#[0-9a-fA-F]{6}/g;

/** An in-game text with its tags highlighted and the API's problems marked where they are. */
function TagTextFormField({
  label,
  hint,
  field: textField,
  multiline = false,
}: TagTextFormFieldProps) {
  const { t } = useTranslation("web");
  const field = useFieldContext<string>();
  const error = useFieldError();
  const preview = useTextPreview(textField, field.state.value);
  const problems = preview.data?.errors ?? [];
  const first = problems[0];
  return (
    <Field
      label={label}
      hint={hint}
      error={
        first === undefined
          ? error
          : problems.length > 1
            ? t("texts.moreProblems", {
                problem: textProblem(t, first),
                count: problems.length - 1,
              })
            : textProblem(t, first)
      }
    >
      {(control) => (
        <TagTextField
          {...control}
          value={field.state.value}
          onChange={field.handleChange}
          problems={problems}
          placeholders={preview.data?.placeholders ?? []}
          recentColours={[
            ...new Set(field.state.value.match(HEX_COLOUR) ?? []),
          ]}
          multiline={multiline}
        />
      )}
    </Field>
  );
}

/**
 * A contract zod schema as the validator of a form typed by the contract's TypeScript model. orval's two outputs
 * differ only in that zod's optional nulls also admit `undefined`, which the form never holds.
 */
export function contractSchema<T>(
  schema: StandardSchemaV1,
): StandardSchemaV1<T> {
  return schema as StandardSchemaV1<T>;
}

/** The same for a page that edits its subject's `settings` in place, out of the update's body. */
export function settingsSchema<S>(
  body: z.ZodObject<{ settings: z.ZodType }>,
): StandardSchemaV1<{ settings: S }> {
  return contractSchema(body.pick({ settings: true }));
}

/** Validators of a text that has to be there: spaces alone are none, though the contract's shortest length takes them. */
export function filledIn(t: TFunction<"web">) {
  return {
    onChange: ({ value }: { value: string }) =>
      value.trim() === "" ? t("forms.required") : undefined,
  };
}

export const { useAppForm, withFieldGroup } = createFormHook({
  fieldContext,
  formContext,
  fieldComponents: {
    TextField,
    NumberField,
    SelectField,
    SegmentedField,
    ComboboxField,
    SwitchField,
    TagTextFormField,
  },
  formComponents: {},
});

/** An empty number is no null, which JSON makes of both. */
const written = (entry: unknown) =>
  JSON.stringify(entry, (_, value) =>
    Number.isNaN(value) ? String(value) : value,
  );

/** Entries of a list have no names: one that was replaced counts once, wherever it stands, and so does another order. */
function countEntries(
  before: readonly unknown[],
  after: readonly unknown[],
): number {
  const gone = before.map(written);
  const now = after.map(written);
  const left = new Map<string, number>();
  for (const entry of gone) left.set(entry, (left.get(entry) ?? 0) + 1);
  const kept = now.filter((entry) => {
    const count = left.get(entry) ?? 0;
    left.set(entry, count - 1);
    return count > 0;
  }).length;
  const changed = Math.max(gone.length, now.length) - kept;
  return changed > 0 || gone.every((entry, at) => entry === now[at])
    ? changed
    : 1;
}

/** How many leaf values differ between two form states, for the save bar's count (D-0210). */
export function countChanges(before: unknown, after: unknown): number {
  if (Array.isArray(before) && Array.isArray(after)) {
    return countEntries(before, after);
  }
  if (
    typeof before === "object" &&
    before !== null &&
    typeof after === "object" &&
    after !== null
  ) {
    const keys = new Set([...Object.keys(before), ...Object.keys(after)]);
    return [...keys].reduce(
      (sum, key) =>
        sum + countChanges(Reflect.get(before, key), Reflect.get(after, key)),
      0,
    );
  }
  return Object.is(before, after) ? 0 : 1;
}

/** What the contract finds wrong with one value outside a form, in the catalog's words, or none. */
export function problemIn(
  schema: z.ZodType,
  value: unknown,
): string | undefined {
  const { error } = schema.safeParse(value);
  return error?.issues[0]?.message;
}

/** Puts zod's messages for the contract's schemas into the catalog's words (D-0050); called once at start. */
export function localizeValidation(t: TFunction<"web">): void {
  z.config({
    customError: (issue) => {
      // An empty name breaks its pattern too, but what is wrong with it is that it is empty.
      if (issue.input === "") return t("forms.required");
      switch (issue.code) {
        case "invalid_type":
          return issue.expected === "number"
            ? t("forms.number")
            : issue.expected === "int"
              ? t("forms.whole")
              : t("forms.required");
        case "too_small":
          return t(
            issue.origin === "string" ? "forms.longer" : "forms.atLeast",
            { limit: String(issue.minimum) },
          );
        case "too_big":
          return t(
            issue.origin === "string" ? "forms.shorter" : "forms.atMost",
            { limit: String(issue.maximum) },
          );
        default:
          return t("forms.invalid");
      }
    },
  });
}

/** [typed] where it differs from [sent], [saved] everywhere else: what was typed while [sent] was on its way stays. */
export function keepEdits<T>(sent: T, typed: T, saved: T): T {
  if (countChanges(sent, typed) === 0) return saved;
  if (!isRecord(sent) || !isRecord(typed) || !isRecord(saved)) return typed;
  return Object.fromEntries(
    Object.keys(typed).map((key) => [
      key,
      keepEdits(sent[key], typed[key], saved[key]),
    ]),
  ) as T;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

/** Whether two states show the same on the form, which has no field for maintenance: that has an action of its own. */
function sameFields(one: object, other: object): boolean {
  return (
    countChanges(
      { ...one, maintenance: null },
      { ...other, maintenance: null },
    ) === 0
  );
}

/** What an editor edits carries the version a save must be based on (D-0069). */
export interface Versioned {
  version: number;
}

export interface SettingsFormOptions<
  V extends Versioned,
  S extends object,
  A extends { data: V },
> {
  view: V;
  settingsOf: (view: V) => S;
  schema: StandardSchemaV1<{ settings: S }>;
  save: (settings: S, base: V) => Promise<A>;
  /** As a save goes out. */
  onSending: () => void;
  /** `base` is what the edits began from. */
  onSaved: (answer: A, base: V) => void;
  /** `showLatest` makes the form take that view, dropping the edits. */
  onFailed: (
    error: unknown,
    base: V,
    showLatest: (latest: V) => void,
  ) => Promise<void>;
}

/**
 * An in-place editor for a resource's settings. A newer view replaces the one it edits only while nothing is edited, or
 * when both show the same on the form, so a refetch never drops edits. `save` gets `base`, the view the edits started
 * from, whose version makes a stale save be refused (D-0069, D-0210).
 */
export function useSettingsForm<
  V extends Versioned,
  S extends object,
  A extends { data: V },
>({
  view,
  settingsOf,
  schema,
  save,
  onSending,
  onSaved,
  onFailed,
}: SettingsFormOptions<V, S, A>) {
  // `seen` is the newest view considered; edits typed since `sent` outlive the start, without it none do.
  const [start, setStart] = useState<{ base: V; seen: V; sent?: S }>({
    base: view,
    seen: view,
  });
  const { base, seen } = start;
  const form = useAppForm({
    defaultValues: { settings: settingsOf(base) },
    validators: { onChange: schema },
    // Without it, a Save pressed while a text is still being checked is dropped; saving checks every field anyway.
    canSubmitWhenInvalid: true,
    onSubmit: async ({ value }) => {
      onSending();
      try {
        const answer = await save(value.settings, base);
        setStart({ base: answer.data, seen: view, sent: value.settings });
        onSaved(answer, base);
      } catch (error) {
        await onFailed(error, base, (latest) =>
          setStart({ base: latest, seen: latest }),
        );
      }
    },
  });
  const changes = useStore(form.store, (state) =>
    countChanges(settingsOf(base), state.values.settings),
  );
  const saving = useStore(form.store, (state) => state.isSubmitting);
  // The form takes a new start only once it is rendered, or the form's old defaults would overwrite the kept edits.
  const filled = useRef(start);
  useEffect(() => {
    if (filled.current === start) return;
    filled.current = start;
    const saved = settingsOf(start.base);
    const typed = form.state.values.settings;
    form.reset({ settings: saved });
    if (start.sent !== undefined && countChanges(start.sent, typed) > 0) {
      const settings = keepEdits(start.sent, typed, saved);
      form.reset({ settings }, { keepDefaultValues: true });
    }
  }, [start, form, settingsOf]);
  useEffect(() => {
    if (view === seen || view.version < base.version) return;
    const sent = settingsOf(base);
    if (changes === 0 || sameFields(sent, settingsOf(view))) {
      setStart({ base: view, seen: view, sent });
    }
  }, [view, seen, base, changes, settingsOf]);
  return { form, changes, saving };
}

/** A view that holds its settings as `settings`, as groups, NPCs and the network do. */
export interface VersionedSettings<S> extends Versioned {
  settings: S;
}

/**
 * The body of a settings save whose maintenance flag has an action of its own: the flag stays as the edits' base
 * had it, so a save never switches maintenance (groups, the network).
 */
export function keepingMaintenance<S extends { maintenance: boolean }>(
  { settings, version }: VersionedSettings<S>,
  base: VersionedSettings<S>,
): VersionedSettings<S> {
  return {
    settings: { ...settings, maintenance: base.settings.maintenance },
    version,
  };
}
