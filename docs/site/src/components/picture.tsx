interface PictureProps {
  light: string;
  dark: string;
  alt: string;
  /** Its size on a page that has the room, in CSS pixels. */
  width: number;
  height: number;
  /** A line around it, for a screenshot whose edge would get lost on the page. */
  framed?: boolean;
}

/** A picture in both colour schemes, of which the page shows the one that fits. */
export function Picture({ light, dark, alt, framed, ...size }: PictureProps) {
  const look = `mx-auto h-auto max-w-full ${framed ? "rounded-lg border" : ""}`;
  return (
    <>
      <img src={light} alt={alt} {...size} className={`${look} dark:hidden`} />
      <img
        src={dark}
        alt={alt}
        {...size}
        className={`${look} hidden dark:block`}
      />
    </>
  );
}
