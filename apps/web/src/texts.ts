import type {
  TextErrorView,
  TextPreview,
  TextPreviewRequestField,
  TextSpanView,
} from "@ogcloud/api-client";
import { useTextPreviewHook } from "@ogcloud/api-client/react";
import {
  keepPreviousData,
  type QueryClient,
  useQuery,
  useQueryClient,
} from "@tanstack/react-query";
import type { TFunction } from "i18next";
import { useTranslation } from "react-i18next";
import { TYPING_PAUSE_MS, useDebounced } from "./debounce.ts";

// In-game texts are checked and drawn by the API, never parsed here (D-0202).

const PREVIEW_KEY = "text-preview";

/** Which clients a text is drawn for: 1.16 and newer, or older ones in the nearest colours (D-0204). */
export type Client = "modern" | "legacy";

const NO_SPANS: readonly TextSpanView[] = [];

/** A previewed text as one kind of client draws it; nothing while it is unknown or invalid. */
export function spansOf(
  { data }: { data?: TextPreview | undefined },
  client: Client = "modern",
): readonly TextSpanView[] {
  return data?.rendering?.[client] ?? NO_SPANS;
}

/** Checks and previews of one text share an answer. */
const previewKey = (
  field: TextPreviewRequestField,
  text: string,
  values?: PlaceholderValues,
) => [PREVIEW_KEY, field, text, values ?? null];

/** Plain text for some placeholders in place of the API's samples, such as a player's name (D-0238). */
export type PlaceholderValues = Readonly<Record<string, string>>;

type Preview = (
  field: TextPreviewRequestField,
  text: string,
  values?: PlaceholderValues,
) => Promise<TextPreview>;

function usePreview(): Preview {
  const preview = useTextPreviewHook();
  return async (field, text, values) =>
    (
      await preview({
        field,
        text,
        ...(values === undefined ? {} : { values }),
      })
    ).data;
}

function cached(
  client: QueryClient,
  preview: Preview,
  field: TextPreviewRequestField,
  text: string,
) {
  return client.fetchQuery({
    queryKey: previewKey(field, text),
    queryFn: () => preview(field, text),
    staleTime: Number.POSITIVE_INFINITY,
  });
}

/** How a text looks to modern and older clients, or what keeps it from being saved; asked once the typing pauses. */
export function useTextPreview(
  field: TextPreviewRequestField,
  text: string,
  values?: PlaceholderValues,
) {
  const preview = usePreview();
  const settled = useDebounced(text, TYPING_PAUSE_MS);
  return useQuery({
    queryKey: previewKey(field, settled, values),
    queryFn: () => preview(field, settled, values),
    placeholderData: keepPreviousData,
    staleTime: Number.POSITIVE_INFINITY,
  });
}

/** A field validator that refuses texts the API refuses, so a form cannot save them; a failed check refuses none. */
export function useTextValidator(field: TextPreviewRequestField) {
  const { t } = useTranslation("web");
  const client = useQueryClient();
  const preview = usePreview();
  return {
    onChangeAsyncDebounceMs: TYPING_PAUSE_MS,
    onChangeAsync: async ({ value }: { value: string }) => {
      try {
        const first = (await cached(client, preview, field, value)).errors[0];
        return first === undefined ? undefined : textProblem(t, first);
      } catch (error) {
        // Without a check the save goes ahead; the API checks the text again when it is saved (D-0205).
        console.error(`Could not check the ${field} text`, error);
        return undefined;
      }
    },
  };
}

/** A text problem in the catalog's words, from its code (D-0205). */
export function textProblem(t: TFunction<"web">, error: TextErrorView): string {
  return t(`texts.errors.${error.code}`);
}
