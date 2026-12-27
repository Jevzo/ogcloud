import type { ReactNode } from "react";

/** A link in a sentence of the catalog, which brings its text. */
export function TextLink({
  href,
  children,
}: {
  href: string;
  children?: ReactNode;
}) {
  return (
    <a href={href} className="text-link">
      {children}
    </a>
  );
}
