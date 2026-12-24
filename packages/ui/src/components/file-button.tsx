import { useRef } from "react";
import { Button, type TextButtonProps } from "./button.tsx";

interface FileButtonProps extends Omit<TextButtonProps, "onClick"> {
  /** What the browser's file chooser offers, as in a file input's `accept`. */
  accept: string;
  onPick: (file: File) => void;
}

/** A button that lets the browser choose a file and hands it over. */
export function FileButton({ id, accept, onPick, ...button }: FileButtonProps) {
  const input = useRef<HTMLInputElement>(null);
  return (
    <>
      <input
        ref={input}
        // A field's label goes to the input: on the button it would replace what the button says.
        id={id}
        type="file"
        accept={accept}
        hidden
        onChange={(event) => {
          const file = event.target.files?.[0];
          // Emptied, so picking the same file again counts as a pick.
          event.target.value = "";
          if (file !== undefined) onPick(file);
        }}
      />
      <Button {...button} onClick={() => input.current?.click()} />
    </>
  );
}
