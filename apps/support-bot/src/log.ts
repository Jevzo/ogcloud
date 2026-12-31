/** One JSON object per line, as OgCloud's own services write them. */
export const log = {
  info: (message: string, fields: object = {}) =>
    write("INFO", message, fields),
  error: (message: string, error: unknown, fields: object = {}) =>
    write("ERROR", message, {
      ...fields,
      error: told(error),
    }),
};

/** With what caused it, but never whole: Discord's errors carry what was sent, names and messages included. */
function told(error: unknown): string {
  if (!(error instanceof Error)) return String(error);
  const own = error.stack ?? error.message;
  return error.cause ? `${own}\ncaused by ${told(error.cause)}` : own;
}

function write(level: string, message: string, fields: object) {
  const time = new Date().toISOString();
  console.log(JSON.stringify({ time, level, message, ...fields }));
}
