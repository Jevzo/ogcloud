import i18next, { type i18n, type Resource } from "i18next";

export const defaultLanguage = "en";

/** An initialised i18next instance over bundled catalogs. */
export function create(
  resources: Resource,
  defaultNS: string,
  language: string = defaultLanguage,
): i18n {
  const instance = i18next.createInstance();
  instance.init({
    lng: language,
    fallbackLng: defaultLanguage,
    defaultNS,
    resources,
    // Catalogs are bundled, so initialisation completes synchronously.
    initAsync: false,
    // React escapes rendered values itself.
    interpolation: { escapeValue: false },
  });
  return instance;
}
