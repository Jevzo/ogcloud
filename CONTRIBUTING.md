# Contributing to OgCloud

Bugs and ideas are welcome as [issues](https://github.com/Jevzo/ogcloud/issues) or on the [Discord](https://discord.gg/pE9gCBm822).

To send in code:

1. **Talk about it first** on the Discord, unless it is small, so that nobody builds the same thing twice.
2. **Accept the [contributor agreement](apps/support-bot/agreement.md)** once: type `/contribute` on the Discord and name your GitHub
   account. Your code stays yours, and OgCloud may use it for good. Write the number you get into your first pull request, as
   "Contributor agreement #12": it shows that the account is yours. Without it nothing can be merged.
3. **Check it** with `mise run check` (`mise install` gets every tool), and write commit messages as
   [Conventional Commits](https://www.conventionalcommits.org), such as `fix(gateway): …`.

macOS, Linux and Windows all work. On Windows you need [what the cluster on your machine needs](https://docs.ogcloud.dev/try-it/), and
two tools the other systems bring along or their package managers have: `winget install BrechtSanders.WinLibs.POSIX.UCRT` (gcc, for
Go's race detector) and `winget install jqlang.jq` (for `mise run check:images`). The template loader's tests and the
install tests on k3d (`mise run test:k3s`, `test:restore` and `test:upgrade`) run on Linux and macOS only; CI runs them all.
