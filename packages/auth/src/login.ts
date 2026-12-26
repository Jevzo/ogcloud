/** A login as the dashboard's pages use it, whoever holds its tokens: this browser, or the desktop app around the page. */
export interface Login {
  /** A valid access token; throws SignInRequired without a login. */
  accessToken(): Promise<string>;
  /**
   * Drops the access token, so the next one carries fresh permissions, e.g. after a Minecraft link (D-0106). With a
   * `refused` token only that one, since another call may have renewed it already.
   */
  forgetAccessToken(refused?: string): void;
  /** Signs in as far as this page can and tells where it goes next, `returnTo` in the end. */
  beginSignIn(returnTo: string): Promise<URL>;
  /** Ends the login and tells where the page goes next. A failure throws with the login kept, to try again. */
  signOut(): Promise<URL>;
}
