import { Check } from "lucide-react";
import {
  Checkbox as CheckboxPrimitive,
  Switch as SwitchPrimitive,
} from "radix-ui";
import type { ComponentProps, ReactNode } from "react";
import { useId } from "react";
import { cn } from "../lib/cn.ts";

interface LabelledProps {
  label: ReactNode;
  description?: ReactNode;
}

function Labelled({ id, label, description }: LabelledProps & { id: string }) {
  return (
    <span className="flex flex-col">
      <label htmlFor={id} className="cursor-pointer font-label">
        {label}
      </label>
      {description === undefined ? null : (
        <span className="text-small text-text-2">{description}</span>
      )}
    </span>
  );
}

export function Switch({
  label,
  description,
  className,
  ...props
}: LabelledProps &
  Omit<ComponentProps<typeof SwitchPrimitive.Root>, "children">) {
  const id = useId();
  return (
    <div className={cn("flex items-start gap-3", className)}>
      <SwitchPrimitive.Root
        id={id}
        data-skeleton=""
        {...props}
        className="relative mt-0.5 h-5 w-9 shrink-0 cursor-pointer rounded-full bg-surface-3 after:absolute after:-inset-1 shadow-[inset_0_0_0_1px_var(--og-border-control)] disabled:cursor-not-allowed disabled:opacity-45 data-[state=checked]:bg-accent data-[state=checked]:shadow-none"
      >
        <SwitchPrimitive.Thumb className="block size-4 translate-x-0.5 rounded-full bg-text-3 shadow-raised transition-transform data-[state=checked]:translate-x-4.5 data-[state=checked]:bg-on-accent" />
      </SwitchPrimitive.Root>
      <Labelled id={id} label={label} description={description} />
    </div>
  );
}

export function Checkbox({
  label,
  description,
  className,
  ...props
}: LabelledProps &
  Omit<ComponentProps<typeof CheckboxPrimitive.Root>, "children">) {
  const id = useId();
  return (
    <div className={cn("flex items-start gap-2.5", className)}>
      <CheckboxPrimitive.Root
        data-skeleton=""
        id={id}
        {...props}
        className="relative mt-0.5 grid size-4 shrink-0 cursor-pointer place-items-center rounded-small border border-border-control bg-surface after:absolute after:-inset-1.25 disabled:cursor-not-allowed disabled:opacity-45 data-[state=checked]:border-accent data-[state=checked]:bg-accent"
      >
        <CheckboxPrimitive.Indicator>
          <Check
            aria-hidden="true"
            size={12}
            strokeWidth={3}
            className="text-on-accent"
          />
        </CheckboxPrimitive.Indicator>
      </CheckboxPrimitive.Root>
      <Labelled id={id} label={label} description={description} />
    </div>
  );
}
