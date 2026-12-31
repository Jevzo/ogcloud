const hour = 60 * 60_000;

/** Lets each person do something only so often within an hour. It forgets when the bot starts anew. */
export class Throttle {
  private readonly most: number;
  private readonly now: () => Date;
  private readonly times = new Map<string, number[]>();

  constructor(most: number, now: () => Date) {
    this.most = most;
    this.now = now;
  }

  /** Whether [who] may do it once more, which counts as having done it. */
  allows(who: string): boolean {
    const now = this.now().getTime();
    for (const [person, times] of this.times) {
      const recent = times.filter((time) => time > now - hour);
      if (recent.length > 0) this.times.set(person, recent);
      else this.times.delete(person);
    }
    const times = this.times.get(who) ?? [];
    if (times.length >= this.most) return false;
    this.times.set(who, [...times, now]);
    return true;
  }
}
