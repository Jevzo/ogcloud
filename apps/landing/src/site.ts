import { siteUrl as docsUrl, sourceUrl } from "@ogcloud/docs/site";
import { demoUrl } from "./address.ts";

export { discordUrl, repositoryUrl } from "@ogcloud/docs/site";
export { demoUrl, siteUrl } from "./address.ts";
export { docsUrl };
export const demoCasesUrl = `${demoUrl}/cases`;
export const installUrl = `${docsUrl}/install/requirements/`;
export const sdkUrl = `${docsUrl}/plugins/set-up/`;
export const progressUrl = `${sourceUrl}/README.md#progress`;
export const changelogUrl = `${sourceUrl}/CHANGELOG.md`;
export const licenceUrl = `${sourceUrl}/LICENSE`;
export const privacyDocsUrl = `${docsUrl}/run/privacy/`;

/** Who answers for the landing page and the docs. */
export const publisher = {
  name: "Jeremias Braun",
  street: "Salzachweg 43b",
  town: "5061 Elsbethen",
  email: "jerry@ogcloud.dev",
} as const;
