import { landingUrl, sourceUrl } from "../site.ts";

/** What stands below every page. */
export function SiteNote() {
  return (
    <div className="flex flex-col gap-2 text-sm text-fd-muted-foreground">
      <p>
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
      <p className="flex gap-4">
        <a className="underline" href={landingUrl}>
          ogcloud.dev
        </a>
        <a className="underline" href={`${landingUrl}/imprint/`}>
          Imprint
        </a>
        <a className="underline" href={`${landingUrl}/privacy/`}>
          Privacy
        </a>
        <a className="underline" href="/third-party.txt">
          Third-party licences
        </a>
      </p>
    </div>
  );
}
