import dns from "node:dns";

// Names under localhost are this machine (RFC 6761): browsers, macOS and Linux know that, Windows does not.
dns.lookup = new Proxy(dns.lookup, {
  apply: (lookup, self, [host, ...rest]: [string, ...unknown[]]) =>
    Reflect.apply(lookup, self, [
      host.endsWith(".localhost") ? "localhost" : host,
      ...rest,
    ]),
});
