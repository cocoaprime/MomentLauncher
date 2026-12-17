# Getting help with Moment

Start with the [user guide](GUIDE.md). Your version and Android version appear in **Start → Settings & diagnostics**.

## Common problems

| Symptom | First checks |
| --- | --- |
| The library is empty | Grant access to the folder containing the games. Choose **Rescan** and check **Needs review**. Compare the file with the [format table](GUIDE.md#platform-support). |
| A game appears but won’t launch | Open it in the emulator first. Check the configured emulator, required core and file access. For disc sets, keep the referenced files together. |
| The wrong screen shows the library | Open **Start → Swap screen roles**. In Diagnostics, check whether Android exposes the second display. |
| RoMM still shows an older catalogue | Finish transfers, return to the grid and try **Start → Refresh**. Check server availability and token permissions. A failed refresh preserves the previous complete catalogue. |
| The updater asks for a GitHub token or the old app rejects 0.21.0 | Use [Releases](https://github.com/cocoaprime/MomentLauncher/releases) to install Moment Launcher separately. Follow the [migration guide](GUIDE.md#moving-from-an-earlier-build). |
| Android rejects an APK | Confirm it is for Moment and newer than the installed build. A different signing key can block replacement. Keep your current installation and report the exact message. |
| You want to change launchers | Open Android **Settings → Apps → Default apps → Home app** and select your preferred launcher. |

## Report a problem

Search [existing issues](https://github.com/cocoaprime/MomentLauncher/issues) first. If you can reproduce a new problem, [open an issue](https://github.com/cocoaprime/MomentLauncher/issues/new/choose) with the shortest steps that trigger it. Include the version, device, Android version and what you expected. Mention whether the problem occurs with a controller, touch or both.

Public reports are searchable. Remove server addresses, private paths, account details and credentials. Never attach game files, firmware, keys or unfiltered logs. Use [private security reporting](SECURITY.md) for vulnerabilities.
