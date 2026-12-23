import { createPublicKey, type KeyObject, randomInt, sign } from "node:crypto";
import bedrock from "bedrock-protocol";
import nethernet from "nethernet";

const { SignalStructure, SignalType } = nethernet;

/** The newest Bedrock version bedrock-protocol speaks that Geyser takes. */
const VERSION = "1.26.70";
const SPAWN_TIMEOUT_MS = 90_000;
/** The first of Xbox's user ids; every player needs one of their own, since Floodgate makes their UUID from it. */
const FIRST_XUID = 2_535_400_000_000_000;

/** A Bedrock player, and what they saw. */
export interface BedrockPlayer {
  /** The name Java players and OgCloud see: Floodgate marks Bedrock names with a dot. */
  readonly name: string;
  readonly lines: readonly string[];
  readonly kicked: () => string | undefined;
  readonly say: (message: string) => void;
  readonly leave: () => void;
}

/** What the part of bedrock-protocol's client that its types leave out looks like. */
interface Transport {
  networkId: bigint;
  identity: { privateKey: KeyObject; token: string };
  signalHandler: (signal: Signal) => Promise<void>;
  handleSignal: (signal: unknown) => void;
}

interface Signal {
  readonly type: string;
  readonly connectionId: bigint;
  readonly data: string;
}

interface Client {
  readonly connection: { readonly nethernet: Transport };
  readonly ecdhKeyPair: { readonly privateKey: KeyObject };
  profile: { xuid: string };
  init(): void;
  connect(): void;
  close(): void;
  disconnect(): void;
  emit(event: "error", error: Error): void;
  write(packet: string, fields: object): void;
  queue(packet: string, fields: object): void;
  on(event: string, listener: (packet: never) => void): void;
  once(event: string, listener: (packet: never) => void): void;
}

/** What a client's server list shows of the server at [origin]. */
export async function bedrockServerList(origin: string): Promise<unknown> {
  const response = await fetch(`${origin}/v1/join`);
  if (!response.ok) {
    throw new Error(`${origin} answered ${response.status}`);
  }
  return response.json();
}

/** Joins at [origin] over NetherNet without an Xbox account (D-0162) and resolves once the player stands on a backend. */
export async function joinBedrock(
  origin: string,
  username: string,
): Promise<BedrockPlayer> {
  const client = connect(origin, username);
  const lines: string[] = [];
  let kickReason: string | undefined;
  client.on("text", (packet: { message: string }) => {
    lines.push(packet.message);
  });
  client.on("kick", (packet: { message: string }) => {
    kickReason = packet.message;
  });
  const spawned = new Promise<void>((resolve, reject) => {
    const fail = (reason: string, cause?: Error) => {
      clearTimeout(timer);
      // Before closing, whose own event would otherwise be the reason.
      reject(
        new Error(`Bedrock player ${username} could not join: ${reason}`, {
          cause,
        }),
      );
      client.close();
    };
    const timer = setTimeout(
      () => fail(`no spawn within ${SPAWN_TIMEOUT_MS} ms`),
      SPAWN_TIMEOUT_MS,
    );
    client.once("spawn", () => {
      clearTimeout(timer);
      resolve();
    });
    // Stays for the player's whole life: an error nobody listens for would end the suite.
    client.on("error", (error: Error) => fail(error.message, error));
    client.once("close", () =>
      fail(`the connection ended, kicked: ${kickReason}`),
    );
  });
  client.connect();
  const xuid = String(FIRST_XUID + randomInt(1_000_000_000));
  client.profile.xuid = xuid;
  await spawned;
  return {
    name: `.${username}`,
    lines,
    kicked: () => kickReason,
    say: (message) =>
      client.queue("text", {
        needs_translation: false,
        category: "authored",
        type: "chat",
        source_name: username,
        message,
        xuid,
        platform_chat_id: "",
        has_filtered_message: false,
      }),
    // Without the goodbye, the network keeps the player for about 25 seconds.
    leave: () => client.disconnect(),
  };
}

function connect(origin: string, username: string): Client {
  const client = new bedrock.Client({
    host: new URL(origin).hostname,
    port: Number(new URL(origin).port),
    username,
    offline: true,
    version: VERSION,
    transport: "nethernet",
    nethernet: { networkId: 1n },
    delayedInit: true,
    conLog: null,
  } as never) as unknown as Client;
  client.init();
  signalOverHttp(client, origin);
  acceptResourcePacks(client);
  // Bedrock drops clients that leave its latency checks unanswered.
  client.on(
    "network_stack_latency",
    (packet: { timestamp: unknown; needs_response: boolean }) => {
      if (packet.needs_response) {
        client.queue("network_stack_latency", {
          timestamp: packet.timestamp,
          needs_response: false,
        });
      }
    },
  );
  return client;
}

/** The HTTP join of Bedrock 26.60 and newer, which no nethernet release has yet: the offer goes out as one POST. */
function signalOverHttp(client: Client, origin: string): void {
  const transport = client.connection.nethernet;
  const { privateKey } = client.ecdhKeyPair;
  transport.identity = { privateKey, token: selfSigned(privateKey) };
  const exchange = async (signal: Signal) => {
    const response = await fetch(`${origin}/v1/join/${transport.networkId}`, {
      method: "POST",
      headers: { "content-type": "application/sdp" },
      body: signal.data,
    });
    const answer = await response.text();
    if (!response.ok) {
      throw new Error(`the join was answered ${response.status}: ${answer}`);
    }
    transport.handleSignal(
      new SignalStructure(
        SignalType.ConnectResponse,
        signal.connectionId,
        answer,
      ),
    );
  };
  transport.signalHandler = async (signal) => {
    if (signal.type === SignalType.ConnectRequest) {
      await exchange(signal).catch((error: Error) =>
        client.emit("error", error),
      );
    }
  };
}

function acceptResourcePacks(client: Client): void {
  const accept = () =>
    client.write("resource_pack_client_response", {
      response_status: "completed",
      response_status_name: "resourcepackstackfinished",
      resourcepackids: [],
    });
  client.once("resource_packs_info", () => {
    accept();
    client.once("resource_pack_stack", accept);
    client.queue("client_cache_status", { enabled: false });
    client.queue("request_chunk_radius", { chunk_radius: 4 });
  });
}

/** The token a client signs with its own key to show that the offer is its own. */
function selfSigned(privateKey: KeyObject): string {
  const encode = (value: object) =>
    Buffer.from(JSON.stringify(value)).toString("base64url");
  const now = Math.floor(Date.now() / 1000);
  const cpk = createPublicKey(privateKey as never)
    .export({ format: "der", type: "spki" })
    .toString("base64");
  const body = `${encode({ alg: "ES384", typ: "JWT" })}.${encode({ cpk, iat: now, exp: now + 60 })}`;
  const signature = sign("sha384", Buffer.from(body), {
    key: privateKey,
    dsaEncoding: "ieee-p1363",
  });
  return `${body}.${signature.toString("base64url")}`;
}
