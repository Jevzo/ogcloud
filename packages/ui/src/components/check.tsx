import {
  type ComponentProps,
  createContext,
  type ReactNode,
  type RefObject,
  useContext,
  useRef,
  useState,
} from "react";
import { flushSync } from "react-dom";
import { Field } from "./field.tsx";

/** What is missing or wrong in a small form, by its fields' names. */
export type Problems = Readonly<Record<string, string | undefined>>;

const Marked = createContext<Problems>({});

/** Moves to the first field marked wrong, which also scrolls to it: what is wrong may stand a screen away. */
export function focusFirstInvalid(form: HTMLElement | null): void {
  form?.querySelector<HTMLElement>("[aria-invalid=true]")?.focus();
}

interface Check {
  /** The problems to show: none until somebody tried to go on, and then only of the fields that were there. */
  marked: Problems;
  fields: RefObject<HTMLDivElement | null>;
  submit: () => void;
  reset: () => void;
}

/** Lets a small form's button stay on: pressing it with something wrong marks those fields instead of acting. */
export function useCheck(problems: Problems, onSubmit: () => void): Check {
  const [tried, setTried] = useState<readonly string[]>([]);
  const fields = useRef<HTMLDivElement>(null);
  const reset = () => setTried([]);
  return {
    marked: Object.fromEntries(tried.map((name) => [name, problems[name]])),
    fields,
    reset,
    submit: () => {
      if (Object.values(problems).every((problem) => problem === undefined)) {
        reset();
        onSubmit();
        return;
      }
      // Drawn at once, so the marks are there to move to.
      flushSync(() => setTried(Object.keys(problems)));
      focusFirstInvalid(fields.current);
    },
  };
}

export function CheckedFields({
  check,
  children,
}: {
  check: Check;
  children: ReactNode;
}) {
  return (
    <Marked.Provider value={check.marked}>
      <div ref={check.fields} className="contents">
        {children}
      </div>
    </Marked.Provider>
  );
}

/** A small form on a page; in a dialog, ActionDialog takes this part. */
export function CheckedForm({
  check,
  className,
  children,
}: {
  check: Check;
  className?: string;
  children: ReactNode;
}) {
  return (
    <form
      noValidate
      className={className}
      onSubmit={(event) => {
        event.preventDefault();
        check.submit();
      }}
    >
      <CheckedFields check={check}>{children}</CheckedFields>
    </form>
  );
}

/** A field that shows its form's problem of that name; an `error` of its own shows at once. */
export function CheckedField({
  name,
  error,
  ...field
}: ComponentProps<typeof Field> & { name: string }) {
  const marked = useContext(Marked)[name];
  return <Field {...field} error={error ?? marked} />;
}
