import { distance, ENTRANCE, type Place, TILES, way } from "./geometry.ts";
import type { Random } from "./random.ts";
import { decide, type Scaling, type ServerState } from "./scaling.ts";

export type GroupId = "lobby" | "bedwars" | "survival";

export interface Server {
  id: number;
  group: GroupId;
  slot: number;
  state: ServerState;
  since: number;
}

export interface Player {
  id: number;
  /** Which of the figures' looks they have. */
  look: number;
  /** One of them is TestoThorsten. */
  isThorsten: boolean;
  server: number;
  place: Place;
  /** The way they are on or came by last. */
  trip: { from: Place; starts: number; arrives: number } | null;
}

/** The last thing that happened worth telling. */
export type News =
  | { kind: "starts"; group: GroupId; reason: "fewest" | "load" | "static" }
  | { kind: "stops"; group: GroupId; servers: number }
  | { kind: "crashed"; group: GroupId; moved: number; lost: number };

export interface Network {
  /** In milliseconds since the network was opened. */
  time: number;
  /** How many players want to be online. */
  wanted: number;
  servers: readonly Server[];
  players: readonly Player[];
  scaledAt: Readonly<Record<GroupId, number>>;
  nextId: number;
  news: News | null;
  newsAt: number;
}

export interface Rules {
  scaling: Readonly<Record<GroupId, Scaling>>;
  /** The slots of each group's servers, taken in this order. */
  slots: Readonly<Record<GroupId, readonly number[]>>;
  /** Tiles nobody can stand on, by group. */
  blocked: Readonly<Record<GroupId, readonly number[]>>;
  /** Whether players change servers without a reason. */
  wander: boolean;
}

/** One step of the simulation, in milliseconds. */
export const BEAT = 250;
export const STARTING_TIME = 2_600;
export const STOPPING_TIME = 1_200;
export const CRASHING_TIME = 2_200;
/** How long nothing but another crash replaces the news of a crash. */
export const CRASH_NEWS_TIME = 5_000;
const COOLDOWN = 2_500;
const WANDER_EVERY = 1_500;
const JOINS_PER_BEAT = 2;
const LEAVES_PER_BEAT = 3;
const MOVES_PER_BEAT = 2;
const BLOCKS_PER_MILLISECOND = 0.011;
/** How long after each other the players of a crashed server start to run. */
const FLIGHT_INTERVAL = 45;
export const LOOKS = 8;

/** Where players like to be: about half play a round, a few live in the survival world. */
export function wishes(players: number): Record<GroupId, number> {
  const survival = Math.round(players * 0.15);
  const bedwars = Math.round(players * 0.45);
  return { survival, bedwars, lobby: players - survival - bedwars };
}

/** A network whose players have been on their servers for a while. */
export function openNetwork(
  players: number,
  servers: Record<GroupId, number>,
  rules: Rules,
  random: Random,
): Network {
  const draft = new Draft(
    {
      time: 0,
      wanted: players,
      servers: [],
      players: [],
      scaledAt: { lobby: 0, bedwars: 0, survival: 0 },
      nextId: 0,
      news: null,
      newsAt: 0,
    },
    rules,
    random,
  );
  const wished = wishes(players);
  for (const group of ["bedwars", "lobby", "survival"] as const) {
    for (let count = 0; count < servers[group]; count++)
      draft.addServer(group, "running");
    for (let count = 0; count < wished[group]; count++) {
      const server = draft.emptiest(group);
      if (server) draft.addPlayer(server, null);
    }
  }
  return draft.network;
}

/** The network one beat later. */
export function step(network: Network, rules: Rules, random: Random): Network {
  const draft = new Draft(
    { ...network, time: network.time + BEAT },
    rules,
    random,
  );
  draft.ageServers();
  draft.joinOrLeave();
  draft.spread();
  draft.scale();
  return draft.network;
}

/** A running server dies; whoever was on it goes on to the lobbies while they have room. */
export function crash(
  network: Network,
  rules: Rules,
  random: Random,
  serverId: number,
): Network {
  const draft = new Draft(network, rules, random);
  draft.crash(serverId);
  return draft.network;
}

export function playersOn(network: Network, serverId: number): number {
  return network.players.filter(({ server }) => server === serverId).length;
}

class Draft {
  network: Network;
  private readonly rules: Rules;
  private readonly random: Random;

  constructor(network: Network, rules: Rules, random: Random) {
    this.network = network;
    this.rules = rules;
    this.random = random;
  }

  addServer(group: GroupId, state: ServerState): boolean {
    const slot = this.freeSlot(group);
    if (slot === undefined) return false;
    const { nextId, servers, time } = this.network;
    this.change({
      nextId: nextId + 1,
      servers: [...servers, { id: nextId, group, slot, state, since: time }],
    });
    return true;
  }

  addPlayer(server: Server, from: Place | null) {
    const { nextId, players } = this.network;
    const isThorsten = !players.some((player) => player.isThorsten);
    const place = this.freePlace(server, isThorsten);
    const player: Player = {
      id: nextId,
      look: Math.floor(this.random() * LOOKS),
      isThorsten,
      server: server.id,
      place,
      trip: from && this.trip(from, place, 0),
    };
    this.change({ nextId: nextId + 1, players: [...players, player] });
  }

  ageServers() {
    const { servers, time } = this.network;
    const aged = servers
      .filter(({ state, since }) => {
        if (state === "crashed") return time - since < CRASHING_TIME;
        return state !== "stopping" || time - since < STOPPING_TIME;
      })
      .map((server) =>
        server.state === "starting" && time - server.since >= STARTING_TIME
          ? { ...server, state: "running" as const, since: time }
          : server,
      );
    this.change({ servers: aged });
  }

  joinOrLeave() {
    const missing = this.network.wanted - this.network.players.length;
    for (let count = 0; count < Math.min(missing, JOINS_PER_BEAT); count++) {
      const lobby = this.emptiest("lobby");
      if (!lobby) return;
      this.addPlayer(lobby, ENTRANCE);
    }
    for (let count = 0; count < Math.min(-missing, LEAVES_PER_BEAT); count++)
      this.leave();
  }

  /** Moves players to where they like to be, a few at a time. */
  spread() {
    let moves = 0;
    const wished = wishes(this.network.players.length);
    for (const game of ["bedwars", "survival"] as const) {
      let missing = wished[game] - this.count(game);
      while (missing !== 0 && moves < MOVES_PER_BEAT) {
        const moved =
          missing > 0
            ? this.send(this.fullest("lobby"), this.fullestWithRoom(game))
            : this.send(this.emptiestInUse(game), this.emptiest("lobby"));
        if (!moved) break;
        missing -= Math.sign(missing);
        moves++;
      }
    }
    if (
      moves === 0 &&
      this.rules.wander &&
      this.network.time % WANDER_EVERY < BEAT
    ) {
      const game = this.random() < 0.75 ? "bedwars" : "survival";
      this.send(this.fullest("lobby"), this.fullestWithRoom(game));
      this.send(this.fullest(game), this.emptiest("lobby"));
    }
  }

  scale() {
    for (const group of ["lobby", "bedwars"] as const) {
      if (this.network.time - this.network.scaledAt[group] < COOLDOWN) continue;
      const { start, reason, stop } = decide(
        this.rules.scaling[group],
        this.serversOf(group).map((server) => ({
          ...server,
          players: this.on(server),
        })),
      );
      let changed = stop.length > 0;
      for (const id of stop) this.setState(id, "stopping");
      if (changed) this.tell({ kind: "stops", group, servers: stop.length });
      for (let count = 0; count < start; count++) {
        if (!this.addServer(group, "starting")) break;
        changed = true;
        this.tell({ kind: "starts", group, reason });
      }
      if (changed)
        this.change({
          scaledAt: { ...this.network.scaledAt, [group]: this.network.time },
        });
    }
    // A static group's one server comes back in its own place, where its world is.
    if (
      this.serversOf("survival").length === 0 &&
      this.addServer("survival", "starting")
    )
      this.tell({ kind: "starts", group: "survival", reason: "static" });
  }

  crash(serverId: number) {
    const server = this.network.servers.find(({ id }) => id === serverId);
    if (server?.state !== "running") return;
    this.setState(serverId, "crashed");
    const thrown = this.network.players.filter(
      ({ server: id }) => id === serverId,
    );
    let moved = 0;
    for (const player of thrown) {
      const lobby = this.emptiest("lobby");
      if (lobby) this.move(player, lobby, FLIGHT_INTERVAL * moved++);
      else this.remove(player);
    }
    this.tell({
      kind: "crashed",
      group: server.group,
      moved,
      lost: thrown.length - moved,
    });
  }

  private tell(news: News) {
    const { news: last, newsAt, time } = this.network;
    const isRead = last?.kind !== "crashed" || time - newsAt >= CRASH_NEWS_TIME;
    if (isRead || news.kind === "crashed") this.change({ news, newsAt: time });
  }

  /** The running server with the fewest players that has room for one more. */
  emptiest(group: GroupId): Server | undefined {
    return this.byPlayers(group).find((server) => this.hasRoom(server));
  }

  private emptiestInUse(group: GroupId): Server | undefined {
    return this.byPlayers(group).find((server) => this.on(server) > 0);
  }

  private fullest(group: GroupId): Server | undefined {
    return this.byPlayers(group).at(-1);
  }

  /** Rounds fill up one after the other. */
  private fullestWithRoom(group: GroupId): Server | undefined {
    return this.byPlayers(group).findLast((server) => this.hasRoom(server));
  }

  /** Sends one player who stands still on [from]; false when there is nobody, or nowhere to go. */
  private send(from: Server | undefined, to: Server | undefined): boolean {
    if (!from || !to) return false;
    const still = this.network.players.filter(
      ({ server, trip }) =>
        server === from.id &&
        (trip === null || trip.arrives <= this.network.time),
    );
    const player = still[Math.floor(this.random() * still.length)];
    if (!player) return false;
    this.move(player, to, 0);
    return true;
  }

  private move(player: Player, to: Server, delay: number) {
    const place = this.freePlace(to, player.isThorsten);
    const moved: Player = {
      ...player,
      server: to.id,
      place,
      trip: this.trip(player.place, place, delay),
    };
    this.change({
      players: this.network.players.map((one) =>
        one === player ? moved : one,
      ),
    });
  }

  /** Whoever leaves goes from the emptiest server of the group with the most players too many. */
  private leave() {
    const wished = wishes(this.network.wanted);
    const [group] = (["lobby", "bedwars", "survival"] as const)
      .map((id) => ({ id, tooMany: this.count(id) - wished[id] }))
      .sort((one, other) => other.tooMany - one.tooMany);
    const server = group && this.emptiestInUse(group.id);
    const players = server
      ? this.network.players.filter((player) => player.server === server.id)
      : this.network.players;
    const leaver =
      players.find(({ isThorsten }) => !isThorsten) ??
      this.network.players.find(({ isThorsten }) => !isThorsten) ??
      players[0];
    if (leaver) this.remove(leaver);
  }

  private remove(player: Player) {
    this.change({
      players: this.network.players.filter((one) => one !== player),
    });
  }

  private setState(serverId: number, state: ServerState) {
    this.change({
      servers: this.network.servers.map((server) =>
        server.id === serverId
          ? { ...server, state, since: this.network.time }
          : server,
      ),
    });
  }

  private trip(from: Place, to: Place, delay: number): Player["trip"] {
    const starts = this.network.time + delay;
    const time = distance(way(from, to)) / BLOCKS_PER_MILLISECOND;
    return { from, starts, arrives: starts + time };
  }

  private serversOf(group: GroupId): Server[] {
    return this.network.servers.filter((server) => server.group === group);
  }

  /** A group's running servers, the one with the fewest players first. */
  private byPlayers(group: GroupId): Server[] {
    return this.serversOf(group)
      .filter(({ state }) => state === "running")
      .sort((one, other) => this.on(one) - this.on(other));
  }

  private on(server: Server): number {
    return playersOn(this.network, server.id);
  }

  private count(group: GroupId): number {
    return this.serversOf(group).reduce(
      (sum, server) => sum + this.on(server),
      0,
    );
  }

  private hasRoom(server: Server): boolean {
    return (
      this.on(server) <
      Math.min(
        this.rules.scaling[server.group].playersPerServer,
        TILES - this.rules.blocked[server.group].length,
      )
    );
  }

  private freeSlot(group: GroupId): number | undefined {
    return this.rules.slots[group].find(
      (slot) => !this.network.servers.some((server) => server.slot === slot),
    );
  }

  /** Anywhere on a server, but in front for whoever carries a name, which would cover the server's farther back. */
  private freePlace(server: Server, inFront: boolean): Place {
    const taken = new Set([
      ...this.rules.blocked[server.group],
      ...this.network.players
        .filter((player) => player.server === server.id)
        .map(({ place }) => place.tile),
    ]);
    const free = Array.from({ length: TILES }, (_, tile) => tile).filter(
      (tile) => !taken.has(tile),
    );
    const tile = inFront
      ? free.at(-1)
      : free[Math.floor(this.random() * free.length)];
    if (tile === undefined) throw new Error(`server ${server.id} is full`);
    return { slot: server.slot, tile };
  }

  private change(changes: Partial<Network>) {
    this.network = { ...this.network, ...changes };
  }
}
