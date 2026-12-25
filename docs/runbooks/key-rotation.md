# Rotating the API's keys

Two keys of the API can be replaced while everything keeps running (D-0330):

| Key | Chart value | Infisical | What it does |
| --- | --- | --- | --- |
| Signing key | `api.keys.signing` | `API_SIGNING_KEY`, `API_SIGNING_KEY_K2`, … | Signs access and ID tokens |
| Authenticator key | `api.keys.totp` | `API_TOTP_KEY`, `API_TOTP_KEY_K2`, … | Encrypts the stored secrets of authenticator apps |

Each value is a list of key ids. The first one is in use; the others still open or verify what they made. `k1` is the
key every install starts with, further ids are `k2`, `k3` and so on. Bootstrap generates each new key in Infisical, and
nobody ever sees or types one.

## Steps

Each step is an upgrade of its own. Wait until the API's pods are replaced and ready before the next one.

1. **Add** the new key behind the old one, so every pod knows it before anything uses it:

   ```yaml
   api:
     keys:
       signing: [k1, k2]
       totp: [k1, k2]
   ```

2. **Use it:** put it first, `[k2, k1]`. New tokens carry it at once. Stored authenticators move to it within 15
   minutes; the API logs `Moved … authenticators to the key in use`.
3. **Remove** the old one, `[k2]`, after an hour at the earliest. By then no access token and no Grafana session made
   with the old key is left. An API that finds authenticators still stored under a removed key does not start and names
   the key; the old pods keep serving, so put the key back and wait.
4. Delete the old key in Infisical by hand (`API_SIGNING_KEY` or `API_TOTP_KEY` for `k1`). OgCloud never deletes one.

Never reuse an id: a restored backup may still hold authenticators under it.

## When a key has leaked

- **Signing key:** whoever has it can make tokens with any permission. Do steps 1 to 3 right after one another, without
  the hour. Access tokens signed with the old key stop working, and the apps fetch new ones by themselves.
- **Authenticator key:** it is worth something only together with a copy of the database. Do the steps as above. If the
  database leaked too, everybody with an authenticator should remove it and add a new one afterwards.

## Going back to an older backup

A backup taken before step 2 finished needs the old key. Infisical is restored from the same backup, so it holds that
key; set the chart value to what it was then.
