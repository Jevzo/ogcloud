/** The lines of a source file between `//#region name` and its end, without their common indentation. */
export function region(source: string, name: string): string[] {
  const lines = source.split("\n");
  const start = lines.findIndex((line) => line.trim() === `//#region ${name}`);
  const end = lines.findIndex(
    (line, index) => index > start && line.trim() === "//#endregion",
  );
  if (start < 0 || end < 0) throw new Error(`the source has no region ${name}`);
  const inside = lines.slice(start + 1, end);
  const indentation = Math.min(
    ...inside
      .filter((line) => line.trim() !== "")
      .map((line) => line.length - line.trimStart().length),
  );
  return inside.map((line) => line.slice(indentation));
}
