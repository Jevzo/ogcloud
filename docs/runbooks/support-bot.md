# The support server's bot

The bot of OgCloud's own [Discord server](https://discord.gg/pE9gCBm822) (D-0384). It is no part of OgCloud: no chart and no
release carries it. It runs as one pod in the namespace `ogcloud-support`, with a PostgreSQL of its own beside it that no
network reaches.

| Command | Who | What it does |
| --- | --- | --- |
| `/ask`, or "Search the docs" on a message | everybody | Finds the pages of the docs that fit a question, an error or a log |
| `/ticket`, or the button in the ticket channel | everybody | Opens a private thread for its author and the helpers |
| `/close` | the ticket's author, helpers | Ends a ticket |
| `/support on`, `off` | moderators and everybody above them | Gives them the support role, or takes it back. Every new ticket mentions that role |
| `/support status` | the same | How many have the role, and which tickets wait |
| `/contribute` | everybody | The contributor agreement (D-0385), which gives the contributor role and a number |
| `/contributor <github>` | whoever sees the agreements' channel | Who agreed under that account at GitHub, with their numbers |
| `/setup` | administrators | Chooses the roles and channels, and says which right is missing |

Helpers are whoever has the support role, and moderators also while they are off. Discord takes everybody for a moderator who has
the right "Timeout Members"; to let others use `/support` too, name them under Server Settings > Integrations > the bot. Somebody
else who helps can also get the role by hand, and is mentioned until it is taken away.

Within five minutes of a release on GitHub, the bot posts its notes in the changelog's channel, each release once. It takes the notes
as they are then, so they should be finished before the release is public.

Before you merge a pull request, look for "Contributor agreement #<number>" in it and compare it with `/contributor`. The number
goes from Discord to the account at GitHub, which shows that both belong to the same person: anybody can name anybody's account.

## The first time

1. At <https://discord.com/developers/applications>, choose **New Application**. Under **Installation**, set the install link to
   "None"; under **Bot**, switch **Public Bot** off, so that nobody else adds it. It needs none of the "Privileged Gateway Intents".
2. Under **Bot**, choose **Reset Token** and copy the token. It goes into a file, never into a chat:

   ```sh
   mkdir -p ~/.config/ogcloud-support && (umask 077 && pbpaste > ~/.config/ogcloud-support/discord-token)
   ```

3. Let it into the server with this address, where `<id>` is the "Application ID" under **General Information**. It asks for View
   Channels, Send Messages, Embed Links, Read Message History, Manage Roles, Manage Threads, Create Private Threads and Send
   Messages in Threads:

   ```text
   https://discord.com/oauth2/authorize?client_id=<id>&scope=bot+applications.commands&permissions=361045773312
   ```

4. Start it (below) with its token.
5. On the server, make a role for the helpers and one for contributors, a channel for tickets and one for the changelog that
   everybody sees, and two that only the team and the bot see: one for new tickets, one for agreements. The bot's own role has to
   stand above both roles, and it needs the right "Mention @everyone, @here and All Roles" in the channel for new tickets. Then run
   `/setup`, which checks all of it and posts the button.

## Start it, or update it

From a checkout, with Docker running here. The token is needed the first time and when it changes:

```sh
OGCLOUD_SSH="root@<server>" deploy/support-bot/deploy.sh --token < ~/.config/ogcloud-support/discord-token
OGCLOUD_SSH="root@<server>" deploy/support-bot/deploy.sh
```

Tickets and agreements stay; the bot is away for a few seconds. Its log says `ready` once Discord took its commands:

```sh
kubectl -n ogcloud-support logs support-bot-0 -c bot
```

## Before the server is wiped

Its database goes with the server. Save it first, and keep the file as private as the names in it:

```sh
(umask 077 && ssh root@<server> "kubectl -n ogcloud-support exec support-bot-0 -c postgres -- pg_dump -U support support" \
  > ~/.config/ogcloud-support/database.sql)
```

After the next start, put it back in place of the empty one and restart the bot:

```sh
(echo "drop schema public cascade; create schema public;" && cat ~/.config/ogcloud-support/database.sql) |
  ssh root@<server> "kubectl -n ogcloud-support exec -i support-bot-0 -c postgres -- psql -U support -q -v ON_ERROR_STOP=1 --single-transaction support"
ssh root@<server> "kubectl -n ogcloud-support rollout restart statefulset/support-bot"
```

## What it keeps

- **Agreements** for good, each with the text it was about: name, Discord, GitHub, time. They also stand in the agreements'
  channel. To change the text, edit `apps/support-bot/agreement.md` and raise its version; who accepted an older one stays bound to
  that one. Whoever never sent in anything may have theirs deleted: remove its post, and with its number run
  `kubectl -n ogcloud-support exec support-bot-0 -c postgres -- psql -U support -c "delete from agreements where id = <number>"`.
- **Tickets**: author, subject, helper and times, until 90 days after they were closed. What was written is in the threads, on
  Discord alone.
- **When the newest release came out** that it posted. Who is on duty stands in Discord alone: it is who has the role.
