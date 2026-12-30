import { loginState } from "@ogcloud/api-client";
import { send } from "./http.ts";

// The login chain's logout, posted with the login pages' CSRF token (D-0227).
const LOGOUT_PATH = "/login/logout";

/** Ends the API's login session in this browser, so signing out needs no ID token (D-0227). */
export async function endLoginSession(origin: string): Promise<void> {
  const { csrf } = (await loginState({ origin, fetch: send })).data;
  const response = await send(`${origin}${LOGOUT_PATH}`, {
    method: "POST",
    headers: { [csrf.headerName]: csrf.token },
  });
  if (!response.ok) {
    throw new Error(`${LOGOUT_PATH} answered ${response.status}`);
  }
}
