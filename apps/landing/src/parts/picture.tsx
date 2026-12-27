interface PictureProps {
  light: string;
  dark: string;
  alt: string;
}

/** A screenshot of the dashboard, in the colour scheme the visitor's system asks for. */
export function Picture({ light, dark, alt }: PictureProps) {
  return (
    <picture>
      <source media="(prefers-color-scheme: dark)" srcSet={dark} />
      <img
        src={light}
        alt={alt}
        width={1280}
        height={800}
        loading="lazy"
        className="h-auto w-full rounded-card border border-border shadow-overlay"
      />
    </picture>
  );
}
