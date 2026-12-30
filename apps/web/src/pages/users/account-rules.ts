import { UserCreateBody } from "@ogcloud/api-client/zod";
import type { TFunction } from "i18next";
import { problemIn } from "../../form.tsx";

// What the API takes for one (AccountNames.kt); the contract knows its length only.
const EMAIL = /^[^\s@]+@[^\s@]+$/;

/** An email address as the API takes it. */
export function emailAddress(t: TFunction<"web">) {
  return UserCreateBody.shape.email.refine(
    (email) => EMAIL.test(email.trim()),
    { error: () => t("forms.email") },
  );
}

/** What the API would refuse about a new account's name and address, by the names of their fields. */
export function accountProblems(
  { username, email }: { username: string; email: string },
  t: TFunction<"web">,
) {
  return {
    username: problemIn(UserCreateBody.shape.username, username.trim()),
    email: problemIn(emailAddress(t), email.trim()),
  };
}
