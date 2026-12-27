import { sourceUrl } from "../site.ts";

/** What stands below every page. */
export function SiteNote() {
  return (
    <p className="text-sm text-fd-muted-foreground">
      OgCloud is free to use under the{" "}
      <a className="underline" href={`${sourceUrl}/LICENSE`}>
        OgCloud License
      </a>
      , its plugin SDK under{" "}
      <a className="underline" href={`${sourceUrl}/LICENSE-MIT`}>
        MIT
      </a>
      . It is not affiliated with Mojang or Microsoft.
    </p>
  );
}
