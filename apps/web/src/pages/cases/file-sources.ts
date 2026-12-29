import { type CaseFileView, getCaseFileGetUrl } from "@ogcloud/api-client";
import {
  ApiConnectionContext,
  useCaseFileTicketHook,
} from "@ogcloud/api-client/react";
import { useQueryClient } from "@tanstack/react-query";
import { useContext, useEffect, useEffectEvent, useRef, useState } from "react";
import { demoMode } from "../../demo/mode.ts";
import { drawnScreenshot } from "../../demo/screenshots.ts";
import { MINUTE_MS } from "../../timing.ts";

/** A ticket lasts an hour; one this old is not begun with any more. */
const TICKET_FRESH_MS = 50 * MINUTE_MS;
/** What fails under a ticket younger than this does not fail for the ticket. */
const TICKET_JUST_MADE_MS = MINUTE_MS;

const VIDEOS: readonly CaseFileView["type"][] = ["MP4", "WEBM"];

/** The demo has pictures drawn in place of films too. */
export const isPlayed = (file: CaseFileView) => isVideo(file) && !demoMode;

export const isVideo = ({ type }: CaseFileView) => VIDEOS.includes(type);

export interface FileSource {
  /** Where the browser takes the file from; undefined until that is known. */
  url: string | undefined;
  broken: boolean;
  /** To be told what the browser made of it. */
  shown: () => void;
  failed: () => void;
  tryAgain: () => void;
}

/**
 * Lets the browser itself take a file, for which it sends no headers: a ticket in the address opens those of its case.
 * A file keeps its address until it fails itself, since a new one would start a video over.
 */
export function useFileSource(caseId: string, file: CaseFileView): FileSource {
  const origin = useContext(ApiConnectionContext)?.origin ?? "";
  const queries = useQueryClient();
  const newTicket = useCaseFileTicketHook();
  const [ticket, setTicket] = useState<string>();
  const [broken, setBroken] = useState(false);
  /** Set while a second ticket has yet to show that the first one was to blame. */
  const inDoubt = useRef(false);

  const take = async (staleTime: number) => {
    try {
      const found = await queries.fetchQuery({
        queryKey: ["case-file-ticket", caseId],
        queryFn: async () => (await newTicket(caseId)).data.ticket,
        staleTime,
      });
      setBroken(found === ticket);
      setTicket(found);
    } catch {
      setBroken(true);
    }
  };
  const begin = useEffectEvent(() => void take(TICKET_FRESH_MS));
  useEffect(() => {
    if (!demoMode) begin();
  }, []);

  if (demoMode) {
    const nothing = () => {};
    const url = drawnScreenshot(file.id);
    return {
      url,
      broken: false,
      shown: nothing,
      failed: nothing,
      tryAgain: nothing,
    };
  }
  return {
    url:
      ticket === undefined
        ? undefined
        : `${origin}${getCaseFileGetUrl(file.id, { ticket })}`,
    broken,
    shown: () => {
      inDoubt.current = false;
    },
    failed: () => {
      if (inDoubt.current) {
        setBroken(true);
        return;
      }
      inDoubt.current = true;
      void take(TICKET_JUST_MADE_MS);
    },
    tryAgain: () => {
      inDoubt.current = false;
      void take(0);
    },
  };
}
