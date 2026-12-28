import { HttpStatus } from "../http.ts";

/** Why the demo does not do something, answered as the API answers its refusals. */
export class Refusal extends Error {
  readonly status: number;

  constructor(status: number, detail: string) {
    super(detail);
    this.name = "Refusal";
    this.status = status;
  }
}

export function gone(what: string): never {
  throw new Refusal(HttpStatus.NOT_FOUND, `There is no such ${what}`);
}

export function taken(what: string, id: string): never {
  throw new Refusal(HttpStatus.CONFLICT, `${what} ${id} already exists`);
}
