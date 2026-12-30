import type { CaseFileView } from "@ogcloud/api-client";
import { Button, cn } from "@ogcloud/ui";
import { ImageOff } from "lucide-react";
import {
  type ComponentProps,
  type MouseEvent,
  type ReactNode,
  type SyntheticEvent,
  useLayoutEffect,
  useRef,
  useState,
} from "react";
import { flushSync } from "react-dom";
import { useTranslation } from "react-i18next";
import { isPlayed, useFileSource } from "./file-sources.ts";

/** The place a picture or video is shown in, as wide as a screen's. */
export function FileFrame(props: {
  children: ReactNode;
  "data-skeleton"?: string;
}) {
  return (
    <span
      {...props}
      className="grid aspect-video w-full grid-cols-1 grid-rows-1 place-items-center overflow-hidden rounded-control border border-border-subtle bg-surface-3 text-text-3"
    />
  );
}

/** The picture or video itself, or that it cannot be shown. */
export function ShownFile({
  caseId,
  file,
  whole = false,
}: {
  caseId: string;
  file: CaseFileView;
  /** All of it, and in words when there is nothing to see; else it fills a tile. */
  whole?: boolean;
}) {
  const { t } = useTranslation("web");
  const { url, broken, shown, failed, tryAgain } = useFileSource(caseId, file);
  /** How far a video was when it failed. */
  const place = useRef(0);
  if (broken)
    return (
      <span className="flex flex-col items-center gap-2 p-4 text-center text-small">
        <ImageOff size={32} strokeWidth={1.5} aria-hidden="true" />
        {whole ? (
          <>
            {t("cases.files.broken")}
            <Button size="sm" onClick={tryAgain}>
              {t("actions.retry")}
            </Button>
          </>
        ) : null}
      </span>
    );
  // The whole one stands there before its address is known, so the dialog around it starts on it.
  if (!isPlayed(file)) {
    const events = { onLoad: shown, onError: failed };
    if (whole) return <Picture src={url} name={file.name} {...events} />;
    return url === undefined ? null : (
      <img
        src={url}
        alt=""
        loading="lazy"
        {...events}
        className="size-full object-cover"
      />
    );
  }
  return (
    // biome-ignore lint/a11y/useMediaCaption: nobody writes captions for what a player filmed.
    <video
      src={url}
      controls
      aria-label={file.name}
      onLoadedMetadata={({ currentTarget }) => {
        currentTarget.currentTime = place.current;
        shown();
      }}
      onError={({ currentTarget }) => {
        place.current = currentTarget.currentTime;
        failed();
      }}
      onPlay={returnKeys}
      className="size-full object-contain"
    />
  );
}

/** A picture as wide as its frame. A larger one shows in its own size once it is pressed, to scroll around in. */
function Picture({
  src,
  name,
  onLoad,
  onError,
}: Pick<ComponentProps<"img">, "src" | "onError"> & {
  name: string;
  onLoad: () => void;
}) {
  const { t } = useTranslation("web");
  const [larger, setLarger] = useState(false);
  const [full, setFull] = useState(false);
  const around = useRef<HTMLSpanElement>(null);
  const button = useRef<HTMLButtonElement>(null);
  // The arrow keys put it in the place of another one, whose focus is nowhere then, or on the dialog after a video.
  useLayoutEffect(() => {
    const dialog = button.current?.closest("[role=dialog]");
    if ([document.body, dialog].includes(document.activeElement))
      button.current?.focus();
  }, []);
  const turn = ({ currentTarget, clientX, clientY }: MouseEvent) => {
    const box = around.current;
    if (!larger || box === null) return;
    const { left, top, width, height } = currentTarget.getBoundingClientRect();
    // Where it was pressed stays in view; a key presses at the page's corner, which is nowhere in it.
    const share = (at: number, size: number) =>
      at >= 0 && at <= size ? at / size : 0.5;
    const x = share(clientX - left, width);
    const y = share(clientY - top, height);
    flushSync(() => setFull(!full));
    box.scrollTo(
      x * box.scrollWidth - box.clientWidth / 2,
      y * box.scrollHeight - box.clientHeight / 2,
    );
  };
  return (
    <span ref={around} className="grid size-full overflow-auto">
      <button
        ref={button}
        type="button"
        aria-disabled={!larger}
        aria-pressed={full}
        aria-label={larger ? t("cases.files.fullSize", { name }) : name}
        onClick={turn}
        className={cn(
          // The frame would cut off a focus ring that stood around it.
          "m-auto focus-visible:-outline-offset-2",
          !full && "size-full min-h-0",
          larger && (full ? "cursor-zoom-out" : "cursor-zoom-in"),
        )}
      >
        {src === undefined ? null : (
          <img
            src={src}
            alt=""
            onLoad={({ currentTarget: image }) => {
              setLarger(
                full ||
                  image.naturalWidth > image.clientWidth ||
                  image.naturalHeight > image.clientHeight,
              );
              onLoad();
            }}
            onError={onError}
            className={full ? "max-w-none" : "size-full object-contain"}
          />
        )}
      </button>
    </span>
  );
}

/** Chromium keeps every key for its own play button once that was clicked, so Escape would not close the dialog. */
function returnKeys({ currentTarget }: SyntheticEvent<HTMLVideoElement>) {
  if (!currentTarget.matches(":focus-visible"))
    currentTarget.closest<HTMLElement>("[role=dialog]")?.focus();
}
