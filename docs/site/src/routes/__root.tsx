import mascot from "@ogcloud/ui/mascot.png";
import {
  createRootRoute,
  HeadContent,
  Outlet,
  Scripts,
} from "@tanstack/react-router";
import { useFumadocsLoader } from "fumadocs-core/source/client";
import { DocsLayout } from "fumadocs-ui/layouts/notebook";
import { RootProvider } from "fumadocs-ui/provider/tanstack";
import { Search } from "../components/search.tsx";
import { discordUrl, repositoryUrl, siteName } from "../site.ts";
import { loadSiteIndex } from "../site-index.ts";
import styles from "../styles.css?url";

export const Route = createRootRoute({
  loader: () => loadSiteIndex(),
  staleTime: Number.POSITIVE_INFINITY,
  head: () => ({
    meta: [
      { charSet: "utf-8" },
      { name: "viewport", content: "width=device-width, initial-scale=1" },
      { title: siteName },
    ],
    links: [
      { rel: "stylesheet", href: styles },
      { rel: "icon", type: "image/png", href: mascot },
    ],
  }),
  component: Root,
});

function Root() {
  const { pageTree } = useFumadocsLoader(Route.useLoaderData());
  return (
    // The theme script sets the class before React takes over.
    <html lang="en" suppressHydrationWarning>
      <head>
        <HeadContent />
      </head>
      <body className="flex min-h-screen flex-col">
        <RootProvider
          search={{ SearchDialog: Search }}
          theme={{ attribute: ["class", "data-theme"] }}
        >
          <DocsLayout
            tree={pageTree}
            sidebar={{ collapsible: false }}
            nav={{
              mode: "top",
              title: (
                <>
                  <img src={mascot} alt="" className="size-7" />
                  <span className="font-semibold">OgCloud</span>
                </>
              ),
            }}
            githubUrl={repositoryUrl}
            links={[{ text: "Discord", url: discordUrl, external: true }]}
          >
            <Outlet />
          </DocsLayout>
        </RootProvider>
        <Scripts />
      </body>
    </html>
  );
}
