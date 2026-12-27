# The desktop app

Opens the dashboard of each of your networks in a window of its own, watches them from the tray and tells you when
something is wrong (D-0314 to D-0317). It needs nothing on the network's side but a dashboard you can reach.

## Installing

Every [release](https://github.com/Jevzo/ogcloud/releases) carries the packages, named `ogcloud-desktop-<version>-…`:

| System | Package |
| --- | --- |
| macOS 14 or newer, Apple silicon and Intel | `macos.dmg` |
| Windows 10 and 11 | `windows-x64.exe`, or `windows-arm64.exe` |
| Ubuntu 24.04, Debian 13 or newer | `linux-x64.deb`, or `linux-arm64.deb` |
| Fedora 40 or newer | `linux-x64.rpm`, or `linux-arm64.rpm` |
| Other Linux systems | `linux-x64.AppImage`, or `linux-arm64.AppImage` |

Prefer the `.deb` or `.rpm`: they use the system's web view, which gets its security updates with the system. The AppImage
brings its own, which is only as new as the app.

While OgCloud 2 is in alpha, the packages carry no signature that Apple or Microsoft know (D-0317):

- **macOS** refuses to open the app at first. Open it once, then choose "Open Anyway" under System Settings, Privacy &
  Security. After an update macOS may ask once more whether the app may read its sign-ins from the keychain.
- **Windows** shows "Windows protected your PC": choose "More info", then "Run anyway". Where Smart App Control is on,
  Windows blocks the app, and there is no way to allow only this one.

`docs/runbooks/releases.md` tells how to check a package before opening it.

## Updates

The app looks for a newer version when it starts and every 6 hours, and offers it in its own window, in the tray and as a
notification. It installs nothing by itself. It takes only packages signed with OgCloud's key for updates (D-0345), and
only versions newer than its own. An alpha moves on to the real release once there is one; a real release never moves to
an alpha. After an update it opens its window once, also where it had been running without one.

On Linux an installed `.deb` or `.rpm` asks for your password to update. Installing a real release's `.deb` by hand over an
alpha is a downgrade to `apt`, which sorts `2.0.0-alpha.N` after `2.0.0`: add `--allow-downgrades`. The app's own update
does not mind. Every package but the `.rpm` is tested to update itself before a release.

## What it keeps, and where

| | macOS | Windows | Linux |
| --- | --- | --- | --- |
| Networks and settings | `~/Library/Application Support/io.ogwars.cloud.desktop` | `%APPDATA%\io.ogwars.cloud.desktop` | `~/.config/io.ogwars.cloud.desktop` |
| Sign-ins | Keychain | Credential Manager | the desktop's password store, as GNOME Keyring or KWallet |
| Log, 1 MB at most | `~/Library/Logs/io.ogwars.cloud.desktop` | `%LOCALAPPDATA%\io.ogwars.cloud.desktop\logs` | `~/.local/share/io.ogwars.cloud.desktop/logs` |

Removing a network in the app signs it out and deletes everything kept for it. On Linux without a password store the app
works, but asks you to sign in again after every start.

## What a network may do

A network's window shows that network's own pages, so add only networks you trust as much as a website you sign in to. The
app keeps them apart: each has storage of its own, gets only its own login, and cannot reach the other networks' windows. A
sign-in counts only when its answer comes from the network it was for. The app also stops pages that go too far: they may
open at most 5 links and 10 downloads in 10 seconds, show 5 notifications a minute, and use neither camera, microphone nor
location.

A page with unsaved changes asks before its window closes, the app quits or an update goes in. Do the same again within 10
seconds, and it goes through without another question. Quitting from the Dock, logging out and shutting down ask nothing.

## When something is off

- **A network "did not open":** the app says why. It opens the dashboard at the address you gave it, so a browser on the same
  machine should reach it too.
- **No tray icon on GNOME:** it shows tray icons only with an extension such as AppIndicator. There the app quits with its
  last window, unless you switch "Keep running without a window" on in its settings.
- **The list of networks is empty after a crash:** a list the app could not read is kept beside the new one, as
  `networks.json.broken`. While it is there, the app deletes nothing that networks' pages stored.
- **No notifications:** the system may have been told not to show them; look in its notification settings for OgCloud.
