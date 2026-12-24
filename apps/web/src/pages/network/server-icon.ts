/** The only size Minecraft shows in its server list, in pixels. */
const SIDE = 64;
const PNG_URL = "data:image/png;base64,";

/** What the file chooser offers; any other picture the browser reads works too. */
export const ICON_FILES = "image/png,image/jpeg,image/webp";

/** The stored icon as an image's source, or null without one. */
export function iconSource(
  serverIcon: string | null | undefined,
): string | null {
  return serverIcon == null ? null : PNG_URL + serverIcon;
}

/**
 * Scales a picture to a server icon, a 64 × 64 PNG in base64 (D-0291). It stays whole: beside one that is not square
 * the icon is transparent. Rejects a file the browser cannot read as a picture.
 */
export async function toServerIcon(file: File): Promise<string> {
  const picture = await createImageBitmap(file);
  const canvas = document.createElement("canvas");
  canvas.width = SIDE;
  canvas.height = SIDE;
  const context = canvas.getContext("2d");
  if (context === null) throw new Error("The browser has no 2D canvas");
  const scale = SIDE / Math.max(picture.width, picture.height);
  const width = Math.max(1, Math.round(picture.width * scale));
  const height = Math.max(1, Math.round(picture.height * scale));
  // Small pictures are mostly pixel art, which smoothing would blur.
  context.imageSmoothingEnabled = scale < 1;
  context.imageSmoothingQuality = "high";
  context.drawImage(
    picture,
    Math.floor((SIDE - width) / 2),
    Math.floor((SIDE - height) / 2),
    width,
    height,
  );
  picture.close();
  return canvas.toDataURL("image/png").slice(PNG_URL.length);
}
