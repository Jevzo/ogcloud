/** Which roles and channels of the server the bot uses, as an admin chose them with `/setup`. */
export interface Settings {
  supportRoleId: string;
  contributorRoleId: string;
  ticketChannelId: string;
  teamChannelId: string;
  agreementChannelId: string;
  /** None on a server that was set up before the bot posted releases. */
  changelogChannelId: string | undefined;
  /** The message with the button, in the ticket channel. */
  panelMessageId: string;
}

export interface SettingsStore {
  settings(): Promise<Settings | undefined>;
  saveSettings(settings: Settings): Promise<void>;
}
