/** No usable login: the app sends the user to sign in. */
export class SignInRequired extends Error {
  constructor(reason: string) {
    super(reason);
    this.name = "SignInRequired";
  }
}

/**
 * The callback belongs to a sign-in of another tab: the API keeps one sign-in per browser, so tabs that ask together
 * get each other's answers. This tab may ask once more, to land on `returnTo`.
 */
export class OtherTabsSignIn extends SignInRequired {
  readonly returnTo: string;

  constructor(returnTo: string) {
    super("The sign-in callback belongs to another tab's sign-in");
    this.name = "OtherTabsSignIn";
    this.returnTo = returnTo;
  }
}

/** The token endpoint answered with something other than tokens or a refusal, such as 429 from its rate limit. */
export class TokenRequestFailed extends Error {
  readonly status: number;

  constructor(path: string, status: number) {
    super(`${path} answered ${status}`);
    this.name = "TokenRequestFailed";
    this.status = status;
  }
}

/** No answer came at all: this device is offline, or nothing answers at the API's address. */
export class Unreachable extends Error {
  constructor(call: string, options?: ErrorOptions) {
    super(`${call} got no answer`, options);
    this.name = "Unreachable";
  }
}
