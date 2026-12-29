import { type CaseFileView, getCaseFileGetUrl } from "@ogcloud/api-client";
import {
  ApiConnectionContext,
  useCaseFileTicketHook,
} from "@ogcloud/api-client/react";
import { useQuery } from "@tanstack/react-query";
import { useContext, useState } from "react";
import { demoMode } from "../../demo/mode.ts";
import { drawnScreenshot } from "../../demo/screenshots.ts";
import { MINUTE_MS } from "../../timing.ts";

/** A ticket lasts an hour; one this old is not begun with any more. */
const TICKET_FRESH_MS = 50 * MINUTE_MS;
/** What fails under a ticket younger than this does not fail for the ticket. */
const TICKET_JUST_MADE_MS = MINUTE_MS;

const VIDEOS: readonly CaseFileView["type"][] = ["MP4", "WEBM"];

export const isVideo = ({ type }: CaseFileView) => VIDEOS.includes(type);

export interface FileSources {
  /** Where the browser takes a file from; undefined until that is known. */
  of: (file: CaseFileView) => { url: string } | "broken" | undefined;
  /** To be told when the browser could not show what is there. */
  failed: (url: string) => void;
}

/**
 * Lets the browser itself take a case's files, for which it sends no headers: a ticket in the address opens them. The
 * ticket stays the same while it works, since a new address would start a video over.
 */
export function useFileSources(caseId: string, enabled: boolean): FileSources {
  const origin = useContext(ApiConnectionContext)?.origin ?? "";
  const newTicket = useCaseFileTicketHook();
  const [broken, setBroken] = useState<ReadonlySet<string>>(new Set());
  const ticket = useQuery({
    queryKey: ["case-file-ticket", caseId],
    queryFn: async () => (await newTicket(caseId)).data.ticket,
    enabled: enabled && !demoMode,
    staleTime: TICKET_FRESH_MS,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
  });
  return {
    of: (file) => {
      if (demoMode) return { url: drawnScreenshot(file.id) };
      if (ticket.data === undefined)
        return ticket.isError ? "broken" : undefined;
      const url = `${origin}${getCaseFileGetUrl(file.id, { ticket: ticket.data })}`;
      return broken.has(url) ? "broken" : { url };
    },
    failed: (url) => {
      if (Date.now() - ticket.dataUpdatedAt > TICKET_JUST_MADE_MS)
        void ticket.refetch();
      else setBroken((known) => new Set(known).add(url));
    },
  };
}
