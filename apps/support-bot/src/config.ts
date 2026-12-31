export interface Config {
  /** What Discord gave the bot to sign in with. */
  token: string;
  guildId: string;
  docsTexts: string;
  healthPort: number;
}

/** From the environment. The database's own variables (`PGHOST` and so on) are read by its driver. */
export function readConfig(
  env: Record<string, string | undefined>,
  readFile: (path: string) => string,
): Config {
  const value = (name: string) => {
    const found = env[name]?.trim();
    if (!found) throw new Error(`${name} is not set`);
    return found;
  };
  const token = readFile(value("DISCORD_TOKEN_FILE")).trim();
  if (!token) throw new Error("the file DISCORD_TOKEN_FILE names is empty");
  return {
    token,
    guildId: value("DISCORD_GUILD_ID"),
    docsTexts: value("DOCS_TEXTS_URL"),
    healthPort: Number(value("HEALTH_PORT")),
  };
}
