# Moment

**A controller-first Android launcher for your game library.** Browse covers on one screen and see artwork, game details and launch options on the other. Moment works on a single screen too.

[Download the latest stable APK](https://github.com/cocoaprime/MomentLauncher/releases/latest) · [All releases](https://github.com/cocoaprime/MomentLauncher/releases) · [User guide](GUIDE.md) · [Get help](SUPPORT.md)

**Already using Moment Launcher 0.21.0?** Download [0.21.1](https://github.com/cocoaprime/MomentLauncher/releases/tag/v0.21.1) from this repository and install it over the existing app. Keep your data and folder permissions. Future checks use the new public feed.

**Coming from 0.20.x or earlier?** Install **Moment Launcher** alongside the original **Moment** app. Keep the old app until you have checked your games and settings. [Follow the migration guide](GUIDE.md#moving-from-an-earlier-build).

## What you can do

- **Browse your own collection.** Scan one folder with system subfolders, search by title or filename, and keep favourites and recent games close.
- **Choose what goes where.** Swap the library and artwork displays on a dual-screen handheld such as the AYN Thor. Set a preferred display for supported games.
- **Play offline.** Launch local games in compatible emulators and return to your place in the library.
- **Connect to RoMM.** Browse a self-hosted catalogue, compare remote editions with local files and download selected games. Moment checks for changes as you browse. No server add-on is required.
- **Use Moment as Home.** The optional dashboard gives you access to your games, Android apps and system settings.

## Get started

You need **Android 11 or newer**, your own games and a compatible emulator. Moment includes no games, emulators, BIOS files or keys.

1. Install the emulator and confirm it can open one of your games. See [systems, formats and cores](GUIDE.md#platform-support).
2. Open [Releases](https://github.com/cocoaprime/MomentLauncher/releases), choose a stable version and download its `Moment-<version>.apk` asset. Open the APK and follow Android’s prompts.
3. In **Quick setup → Library folder**, select the folder containing your games and grant access. Review any uncertain matches under **Needs review**.
4. Choose a platform and a game. Press **A** for the displayed action or **X** for details. Press **Start** for settings and **Select** to search or filter.

For a remote library, open **Start → Settings & diagnostics → RoMM connection**. Prefer HTTPS. [Set up RoMM and downloads](GUIDE.md#optional-romm-connection).

## Updating Moment

Version 0.21.0 starts a new signing identity and uses the Android package `com.cocoaprime.moment.launcher`. Install it directly from [Releases](https://github.com/cocoaprime/MomentLauncher/releases). The old app’s updater cannot make this transition.

Moment Launcher checks GitHub on opening or returning to the app, at most once every six hours per running session. No GitHub account is required. Stable builds offer stable updates. Release candidates can also offer newer candidates.

Use **Start → Settings & diagnostics → Check for updates** to check immediately. Choose **Download update**, then **Install update**. Moment verifies the APK size, SHA-256, package, version and signing certificate. Android asks for installation approval. You can turn off permission to install from Moment afterwards.

## Planned improvements

- [ ] Add setup wizards for emulators and library storage locations.
- [ ] Add background customisation and refine the interface.
- [ ] Improve the first launch experience and Home screen.
- [ ] Screenscraper integration for metadata w/o RoMM server.

## Licence

Moment is free software under the [GNU General Public License v3.0 or later](LICENSE) (`GPL-3.0-or-later`). See [third-party notices](THIRD_PARTY_NOTICES.md) for bundled dependencies.

## Community

[Report a problem](SUPPORT.md) · [Contribute](CONTRIBUTING.md) · [Code of conduct](CODE_OF_CONDUCT.md) · [Report a security issue](SECURITY.md)

Moment is an independent project. The emulator and server projects linked here maintain their own software.

### Managing local games

Quick setup uses **Library folder** to discover games automatically. To free space, open a local game's Details and choose **Delete from device**, then confirm **Permanently delete file**. This deletes the selected ROM file and its library entry; saves and the RoMM server are unchanged. For CUE/M3U entries, companion tracks and discs are kept because they may be shared. The folder must allow writing. **Remove from library** keeps the original file, so scanning can add it again. Moment's internal downloads retain their **Remove download** action.

In the game grid, RoMM games without an available local copy have slightly darker covers. Installed games retain normal brightness; focus outlines and status badges remain visible.
