import type { GroupView, ScalingLogView } from "@ogcloud/api-client";
import type { Person } from "./crowd.ts";
import {
  firstMachines,
  isComing,
  isInGame,
  isProxy,
  isRequested,
  isRunning,
  isStarting,
  isStopping,
  type Machine,
  markRunning,
  requestMachine,
  SWING_MS,
  startMachine,
  stopMachine,
} from "./servers.ts";

const STEP_MS = 3_000;
/** Steps a stopping server waits for a place for its players: a drain timeout of 60 s and 30 s to go. */
const PATIENCE = 30;
const GAME_MS = 8 * 60_000;
/** How long somebody stays away who left by themselves, and who was kicked. */
const BREAK_MS = 40_000;
const KICKED_MS = 90_000;
/** People at most, each step: who log in, who go from the lobby to a group, who change to a quieter lobby. */
const ARRIVALS = 150;
const WANDERERS = 40;
const DRAWN = 5;
/** What the lobby keeps for itself, a small one half of its places, and how many a group draws that was empty at first. */
const KEPT_IN_LOBBY = 200;
const NEWCOMERS = 24;
const SPARE = 13;
// Coprime to any number of people that is no multiple of it, so those who leave have nothing in common.
const STRIDE = 389;

type Decision = Pick<
  ScalingLogView,
  "groupId" | "action" | "serverId" | "reason"
>;

/** What people and servers go by, which the network around them decides. */
export interface Rules {
  readonly groups: () => readonly GroupView[];
  readonly defaultGroupId: () => string;
  /** Whether the whole network is in maintenance. */
  readonly closed: () => boolean;
  readonly mayPass: (person: Person) => boolean;
  readonly banned: (person: Person) => boolean;
  /** Whether a group gets no servers because its last ones kept failing. */
  readonly paused: (groupId: string) => boolean;
  readonly rolling: (groupId: string) => boolean;
  readonly scaled: (decision: Decision, now: number) => void;
}

function drop<T>(list: T[], item: T): void {
  const index = list.indexOf(item);
  if (index >= 0) list.splice(index, 1);
}

/**
 * The servers of the demo and everybody on them. Players come, go and play as on a real network, and servers follow them
 * by the real autoscaler's rules (`Autoscaler.kt`), without its cooldown.
 */
export class World {
  readonly #rules: Rules;
  readonly #machines: Machine[];
  readonly #away: Person[];
  readonly #liked: ReadonlyMap<string, number>;
  /** The lobby has no games, also when another group becomes the default one. */
  readonly #lobby: string;
  #steppedAt = 0;
  #left = 0;

  constructor(rules: Rules, now: number) {
    this.#rules = rules;
    this.#lobby = rules.defaultGroupId();
    const { machines, away } = firstMachines(SPARE, rules.banned);
    this.#machines = machines;
    this.#away = away;
    away.forEach((person, index) => {
      person.backAt = now + (index + 1) * STEP_MS;
    });
    const liked = new Map<string, number>();
    for (const { view, people } of machines)
      liked.set(view.groupId, (liked.get(view.groupId) ?? 0) + people.length);
    this.#liked = liked;
  }

  machines = (): readonly Machine[] => this.#machines;

  /** Everybody who plays, with the server they are on. */
  online(): { person: Person; machine: Machine }[] {
    return this.#machines.flatMap((machine) =>
      machine.people.map((person) => ({ person, machine })),
    );
  }

  everybody(): Person[] {
    return [...this.#machines.flatMap(({ people }) => people), ...this.#away];
  }

  peopleOn(machine: Machine): readonly Person[] {
    return isProxy(machine)
      ? this.online()
          .map(({ person }) => person)
          .filter(({ proxyId }) => proxyId === machine.view.id)
      : machine.people;
  }

  /** Lets time move on to now. */
  settle(now: number): void {
    for (const machine of this.#machines)
      if (isStarting(machine) && (machine.changesAt ?? 0) <= now)
        markRunning(machine, now);
    if (now - this.#steppedAt < STEP_MS) return;
    this.#steppedAt = now;
    this.clear(now);
    this.#empty(now);
    this.#startRequested(now);
    this.#play(now);
    this.#wander();
    for (const group of this.#rules.groups()) this.#scale(group, now);
    this.#takeBreaks(now);
    this.#comeIn(now);
  }

  start(group: GroupView, now: number): string {
    const machine = requestMachine(group, now);
    this.#machines.push(machine);
    this.#startRequested(now);
    return machine.view.id;
  }

  stop(machine: Machine, now: number): void {
    if (isRunning(machine)) stopMachine(machine, now);
    else if (isComing(machine)) drop(this.#machines, machine);
  }

  kill(machine: Machine, now: number): void {
    this.#remove(machine, now);
  }

  /** Moves somebody to a server or group that takes them; otherwise they stay where they are (D-0325). */
  move(
    person: Person,
    { serverId, groupId }: { serverId?: string; groupId?: string },
  ): void {
    const from = this.#machines.find(({ people }) => people.includes(person));
    const to = serverId
      ? this.#machines.find(({ view }) => view.id === serverId)
      : this.#seat(groupId ?? "");
    if (
      from === undefined ||
      to === undefined ||
      from.view.groupId === groupId ||
      !isRunning(to) ||
      to.people.length >= to.view.maxPlayers ||
      !this.#admits(to.view.groupId, person)
    )
      return;
    drop(from.people, person);
    to.people.push(person);
  }

  kick(person: Person, now: number): void {
    this.#leave(person, now, now + KICKED_MS);
  }

  /** Sends on or away whoever a network, proxy group or group in maintenance no longer takes. */
  clear(now: number): void {
    const groupOf = new Map(
      this.#machines.map(({ view }) => [view.id, view.groupId]),
    );
    for (const { person, machine } of this.online()) {
      if (this.#rules.mayPass(person)) continue;
      if (
        this.#rules.closed() ||
        !this.#admits(groupOf.get(person.proxyId ?? ""), person)
      )
        this.#leave(person, now, now);
      else if (!this.#admits(machine.view.groupId, person)) {
        drop(machine.people, person);
        this.#sendOn(person, now);
      }
    }
  }

  #admits(groupId: string | undefined, person: Person): boolean {
    const group = this.#rules.groups().find(({ id }) => id === groupId);
    return !group?.settings.maintenance || this.#rules.mayPass(person);
  }

  /** Where one more player of a group goes: lobbies fill evenly, game servers one after the other. */
  #seat(groupId: string): Machine | undefined {
    const free = this.#machines
      .filter(
        (machine) =>
          machine.view.groupId === groupId &&
          isRunning(machine) &&
          !isProxy(machine) &&
          !isInGame(machine) &&
          machine.people.length < machine.view.maxPlayers,
      )
      .sort((a, b) => a.people.length - b.people.length);
    return groupId === this.#rules.defaultGroupId() ? free[0] : free.at(-1);
  }

  #leave(person: Person, now: number, backAt: number): void {
    for (const { people } of this.#machines) drop(people, person);
    person.proxyId = null;
    person.leftAt = now;
    person.backAt = backAt;
    this.#away.push(person);
  }

  #seatAtHome(person: Person): Machine | undefined {
    const home = this.#rules.defaultGroupId();
    return this.#admits(home, person) ? this.#seat(home) : undefined;
  }

  /** To the default group, or off the network until it has room again. */
  #sendOn(person: Person, now: number): void {
    const seat = this.#seatAtHome(person);
    if (seat === undefined) this.#leave(person, now, now);
    else seat.people.push(person);
  }

  /** Proxies that take players, each with how many it holds. */
  #openProxies(): { machine: Machine; players: number }[] {
    const players = new Map<string | null, number>();
    for (const { person } of this.online())
      players.set(person.proxyId, (players.get(person.proxyId) ?? 0) + 1);
    return this.#machines
      .filter((machine) => isProxy(machine) && isRunning(machine))
      .map((machine) => ({
        machine,
        players: players.get(machine.view.id) ?? 0,
      }));
  }

  /** Connects somebody through the emptiest proxy that takes them. */
  #connect(
    person: Person,
    proxies: { machine: Machine; players: number }[],
  ): boolean {
    const [proxy] = proxies
      .filter(
        ({ machine: { view }, players }) =>
          players < view.maxPlayers && this.#admits(view.groupId, person),
      )
      .sort((a, b) => a.players - b.players);
    if (proxy === undefined) return false;
    proxy.players += 1;
    person.proxyId = proxy.machine.view.id;
    return true;
  }

  /** A server that is gone at once: its players go on where there is room, a proxy's lose the connection. */
  #remove(machine: Machine, now: number): void {
    const people = [...this.peopleOn(machine)];
    drop(this.#machines, machine);
    for (const person of people)
      if (isProxy(machine)) this.#leave(person, now, now);
      else this.#sendOn(person, now);
  }

  /** Requested servers start, but none of a paused group, and a STATIC group's only once the one before it is gone. */
  #startRequested(now: number): void {
    for (const machine of this.#machines.filter(isRequested)) {
      const { groupId, groupType } = machine.view;
      const waits =
        groupType === "STATIC" &&
        this.#machines.some(
          (other) => other.view.groupId === groupId && !isRequested(other),
        );
      if (!waits && !this.#rules.paused(groupId)) startMachine(machine, now);
    }
  }

  /** Servers that stop let their players go on as others have room, and are gone after the last one. */
  #empty(now: number): void {
    const stopping = this.#machines.filter(
      (machine) => isStopping(machine) && (machine.changesAt ?? 0) <= now,
    );
    const proxies = this.#openProxies();
    for (const machine of stopping) {
      for (const person of [...this.peopleOn(machine)])
        if (isProxy(machine)) {
          if (this.#connect(person, proxies)) person.connectedAt = now;
        } else if (this.#seatAtHome(person) !== undefined) {
          drop(machine.people, person);
          this.#sendOn(person, now);
        }
      machine.waited = (machine.waited ?? 0) + 1;
      if (this.peopleOn(machine).length === 0) drop(this.#machines, machine);
      else if (!isProxy(machine) && machine.waited > PATIENCE)
        this.#remove(machine, now);
    }
  }

  /** A full game server starts its game, and stops when that is over. */
  #play(now: number): void {
    const home = this.#rules.defaultGroupId();
    for (const machine of this.#machines) {
      const { view, people, gameEndsAt } = machine;
      if (
        isRunning(machine) &&
        view.groupType === "DYNAMIC" &&
        view.groupId !== home &&
        view.groupId !== this.#lobby &&
        gameEndsAt === undefined &&
        people.length >= view.maxPlayers
      ) {
        machine.view = { ...view, gameState: "INGAME" };
        machine.gameEndsAt = now + GAME_MS;
      }
    }
    // One game at a time, since all of them are over when a tab that slept wakes up.
    const over = this.#machines.find(
      (machine) =>
        isRunning(machine) &&
        machine.gameEndsAt !== undefined &&
        machine.gameEndsAt <= now,
    );
    if (over === undefined) return;
    over.view = { ...over.view, gameState: "ENDING" };
    stopMachine(over, now);
  }

  /** People go from the lobby to what they like to play, and from a crowded lobby to a quiet one. */
  #wander(): void {
    const home = this.#rules.defaultGroupId();
    const lobbies = this.#machines
      .filter(({ view }) => view.groupId === home)
      .filter(isRunning);
    const quietFirst = () =>
      [...lobbies].sort((a, b) => a.people.length - b.people.length);
    const places = lobbies.reduce((sum, { view }) => sum + view.maxPlayers, 0);
    let spare =
      lobbies.reduce((sum, { people }) => sum + people.length, 0) -
      Math.min(KEPT_IN_LOBBY, places / 2);
    for (const { id, type } of this.#rules.groups()) {
      if (type === "PROXY" || id === home) continue;
      const there = this.#machines
        .filter(({ view }) => view.groupId === id)
        .reduce((sum, { people }) => sum + people.length, 0);
      const missing = (this.#liked.get(id) ?? NEWCOMERS) - there;
      for (let n = Math.min(WANDERERS, missing); n > 0 && spare > 0; n -= 1) {
        // The quietest lobby first, so that it empties and can stop.
        const person = quietFirst()
          .find(({ people }) => people.length > 0)
          ?.people.at(-1);
        if (person === undefined) break;
        this.move(person, { groupId: id });
        spare -= 1;
      }
    }
    const [quiet, crowded] = [quietFirst()[0], quietFirst().at(-1)];
    if (quiet === undefined || crowded === undefined || spare <= 0) return;
    const { people, view } = quiet;
    for (let n = 0; n < DRAWN; n += 1)
      if (
        people.length < view.maxPlayers &&
        people.length < crowded.people.length / 2
      )
        people.push(...crowded.people.splice(-1));
  }

  #scale(group: GroupView, now: number): void {
    const { scaling, maintenance } = group.settings;
    if (maintenance || this.#rules.closed() || this.#rules.paused(group.id))
      return;
    const own = this.#machines.filter(({ view }) => view.groupId === group.id);
    // Only lobbies count as room, so a running game is never stopped.
    const open = own.filter(isRunning).filter((server) => !isInGame(server));
    const coming = own.filter(isComing).length;
    const start = (reason: ScalingLogView["reason"]) =>
      this.#rules.scaled(
        {
          groupId: group.id,
          action: "START",
          serverId: this.start(group, now),
          reason,
        },
        now,
      );
    if (group.type === "STATIC") {
      if (scaling.minOnline > 0 && own.length === 0) start("STATIC");
      return;
    }
    const room = scaling.maxInstances - own.length;
    const missing = scaling.minOnline - open.length - coming;
    if (missing > 0) {
      for (let n = Math.min(missing, room); n > 0; n -= 1) start("MIN_ONLINE");
      return;
    }
    const players = open.map((server) => this.peopleOn(server).length);
    const load = (servers: number) =>
      players.reduce((sum, count) => sum + count, 0) /
      (Math.max(1, servers) * scaling.playersPerServer);
    if (load(open.length + coming) > scaling.scaleUpThreshold) {
      if (room > 0) start("LOAD");
      return;
    }
    if (
      this.#rules.rolling(group.id) ||
      load(open.length) >= scaling.scaleDownThreshold
    )
      return;
    const middle = (scaling.scaleDownThreshold + scaling.scaleUpThreshold) / 2;
    let kept = open.length;
    for (const server of open.filter((_, index) => players[index] === 0)) {
      if (kept <= scaling.minOnline || load(kept - 1) > middle) return;
      kept -= 1;
      stopMachine(server, now);
      this.#rules.scaled(
        {
          groupId: group.id,
          action: "DRAIN",
          serverId: server.view.id,
          reason: "SCALE_DOWN",
        },
        now,
      );
    }
  }

  /** One or two people stop playing for a while; never those a visitor may know by name. */
  #takeBreaks(now: number): void {
    const strangers = this.online().filter(({ person }) => !person.familiar);
    for (let n = Math.round(1 + Math.sin(now / SWING_MS)); n > 0; n -= 1) {
      this.#left += 1;
      const [leaving] = strangers.splice(
        (this.#left * STRIDE) % Math.max(1, strangers.length),
        1,
      );
      if (leaving !== undefined)
        this.#leave(leaving.person, now, now + BREAK_MS);
    }
  }

  /** Whoever wants to play logs in: through a proxy with room, to the default group. */
  #comeIn(now: number): void {
    const home = this.#rules.defaultGroupId();
    const proxies = this.#openProxies();
    const waiting = this.#away.filter(
      (person) =>
        person.backAt <= now &&
        !this.#rules.banned(person) &&
        (!this.#rules.closed() || this.#rules.mayPass(person)) &&
        this.#admits(home, person),
    );
    for (const person of waiting.slice(0, ARRIVALS)) {
      const seat = this.#seat(home);
      if (seat === undefined || !this.#connect(person, proxies)) return;
      drop(this.#away, person);
      person.connectedAt = now;
      seat.people.push(person);
    }
  }
}
