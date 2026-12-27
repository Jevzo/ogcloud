import { DocsPage, DocsTitle } from "fumadocs-ui/layouts/notebook/page";
import { SiteNote } from "./site-note.tsx";

export function NotFound() {
  return (
    <DocsPage footer={{ items: {}, children: <SiteNote /> }}>
      <DocsTitle>This page does not exist</DocsTitle>
      <p>
        It may have moved. Search for it above, or{" "}
        <a href="/" className="underline">
          start at the beginning
        </a>
        .
      </p>
    </DocsPage>
  );
}
