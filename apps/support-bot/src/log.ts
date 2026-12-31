/** One JSON object per line, as OgCloud's own services write them. */
export const log = {
  info: (message: string, fields: object = {}) =>
    write("INFO", message, fields),
  error: (message: string, error: unknown, fields: object = {}) =>
    write("ERROR", message, {
      ...fields,
      error: error instanceof Error ? (error.stack ?? error.message) : error,
    }),
};

function write(level: string, message: string, fields: object) {
  const time = new Date().toISOString();
  console.log(JSON.stringify({ time, level, message, ...fields }));
}
