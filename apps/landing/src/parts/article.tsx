import type { ReactNode } from "react";

/** A page of plain text. */
export function Article({
  title,
  children,
}: {
  title: string;
  children: ReactNode;
}) {
  return (
    <article className="wide part pb-24">
      <h1 className="text-section">{title}</h1>
      <div className="mt-4 grid max-w-prose gap-7">{children}</div>
    </article>
  );
}

export function Passage({
  title,
  children,
}: {
  title: string;
  children: ReactNode;
}) {
  return (
    <section>
      <h2 className="mb-1 text-subhead font-bold">{title}</h2>
      {children}
    </section>
  );
}
