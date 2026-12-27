import { createLandingI18n } from "@ogcloud/i18n/landing";

export const texts = createLandingI18n();
/** For what stands outside of the components: the pages' titles and descriptions. */
export const t = texts.getFixedT(null, "landing");
