import { createServer, type Server } from "node:http";

/** How long the bot may be without Discord before Kubernetes should start it anew. */
const patience = 5 * 60_000;

/** Whether the connection to Discord stands, or broke off so lately that it comes back by itself. */
export class Connection {
  private lostAt: number | undefined;

  private readonly now: () => number;

  constructor(now: () => number) {
    this.now = now;
    this.lostAt = now();
  }

  stands() {
    this.lostAt = undefined;
  }

  broke() {
    this.lostAt ??= this.now();
  }

  get healthy(): boolean {
    return this.lostAt === undefined || this.now() - this.lostAt < patience;
  }
}

export function serveHealth(port: number, connection: Connection): Server {
  return createServer((_, answer) => {
    answer.writeHead(connection.healthy ? 200 : 503).end();
  }).listen(port);
}
