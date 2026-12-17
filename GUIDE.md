# Moment user guide

[Systems and formats](#platform-support) · [Controls and library](#using-the-library) · [Home mode](#optional-android-home) · [RoMM](#optional-romm-connection) · [Downloads](#download-one-game)

## Moving from an earlier build

Version 0.21.0 introduces a new signing key. Android treats **Moment Launcher** as a separate app. Your previous **Moment** installation keeps its own data. Settings, favourites, edits, file permissions, sign-ins and app-private downloads do not transfer automatically.

1. Finish any downloads in the old app. Note your library folder, display preferences, emulator settings and favourite games. Keep the old app installed, especially if you have private downloads.
2. Download the production APK from [Releases](https://github.com/cocoaprime/MomentLauncher/releases). Install it directly and open **Moment Launcher**. Ignore any update offer for this version inside the old app.
3. In **Quick setup → Library folder**, grant access to your existing shared ROMs folder. Let the scan finish. Reconnect RoMM if you use it. Reapply emulator settings and display preferences.
4. Check several games, including one offline. Verify saves in the emulator. Re-download any needed private copies into your shared folder before considering removal of the old app. If anything is missing, keep both apps and [get help](SUPPORT.md).
5. If you use Home mode, choose **Moment Launcher** as your new Home app after checking it. If you connected GitHub in the old app, use **Forget GitHub token** there and revoke that dedicated token on GitHub. The new app cannot access the old app’s credentials.

Uninstalling the old app erases its private data. You can keep it installed. Future production updates use the same new package and signing identity.

## Platform support

Select **Library folder** in Quick setup and grant read access to the collection root. The table describes what Moment can recognize. Launching also depends on the emulator, its setup and the file itself.

| System | Default emulator | Local discovery scope |
|---|---|---|
| GameCube | Official Dolphin | RVZ, GCM, ISO, GCZ. Wii images excluded. |
| Nintendo DS | WatermelonDS | NDS. Open the game in WatermelonDS first. |
| PSP | PPSSPP | PSP ISO, CSO v1 |
| Nintendo 3DS | Azahar | Decrypted base .3ds, .cci, .cxi |
| Game Boy and Game Boy Color | RetroArch · Gambatte | GB and GBC with matching headers |
| Game Boy Advance | RetroArch · mGBA | GBA. gpSP is an optional override. |
| PlayStation | RetroArch · SwanStation | CUE and a sibling MODE2/2352 BIN, or M3U of these sets |
| PlayStation 2 | ARMSX2 | ISO with PS2 boot information. Configure a BIOS first. |
| Super Nintendo | RetroArch · Snes9x | SFC or SMC with recognised mapping and checksum pair |
| Nintendo 64 | RetroArch · Mupen64Plus-Next GLES3 | Z64, V64, N64 with matching byte order |
| Sega Master System | RetroArch · Genesis Plus GX | SMS with a Sega region header |
| Sega Mega Drive / Genesis | RetroArch · Genesis Plus GX | MD or GEN with a recognised console header |
| Game Gear | RetroArch · Genesis Plus GX | GG with a Game Gear region header |
| NES | RetroArch · Mesen | NES with iNES header and complete program |
| Wii U | Cemu for Android or Cidemu | Experimental WUA v1 base game. Choose the installed build in Emulator settings. |
| Switch | Eden | Experimental extracted ExeFS NSP only. Encrypted packages stay in review. Physical validation on hold. |

Install required RetroArch cores in RetroArch. Check **Load Core** and finish the current session before switching games. Keep BIOS files, keys, saves and updates outside the games folder. Moment does not provide them. ZIP, 7z, CHD and ambiguous files remain for review. Some older cartridges lack a recognised header.

## Using the library

On a fresh install, **Quick setup** lets you choose one GameCube or Nintendo DS game, scan one mixed library folder, swap the library and artwork screens or connect to RoMM. Choose **Open library** or press Back to skip. Local setup works offline. After a file import, check its name and select Play when you’re ready. A matching folder scan highlights a game on the shelf. Use **Diagnostics → Quick setup** to return. Reopening an unfinished file or folder step keeps the active choice. Connection drafts are discarded for privacy.

On a normal cold launch into a configured library, **Platforms** shows **All games** and each populated system. Pick a card to open its games. Back returns to that card after closing any active search or collection. Select → Platforms also takes you there. The companion previews up to three real covers. The in-app Platforms screen is separate from the optional Android Home dashboard.

The grid and companion share one selection. The mint outline shows which game will respond. The selected title appears below the grid on a single screen. The other display, when available, shows a fitted cover, title, availability and actions. Use **Start → Swap screen roles** to move the grid. Android assigns display IDs at runtime.

| Default control | In the grid |
|---|---|
| D-pad or left stick | Move one cover. Left and right stop at row edges. Down brings in the next page from below. Up brings back the previous page from above. |
| L1 / R1 | Cycle systems and return to the remembered game in each view. |
| L2 / R2 | Jump a page. Swiping horizontally also changes pages. |
| A | Run the displayed action. Tap a different cover to select it, then tap again to act. |
| X | Open Details for game settings, filename, links or recovery. |
| Y | Toggle favourite. |
| Select | Open View for Search, collections, RoMM, filters and sorting. In Search, X opens controller keys. |
| Start | Open Menu for the library folder, rescan, Downloads, settings, display roles and A/B layout. |
| B / Back | Close the current layer or clear filters before leaving. |

In menus, move to an enabled row with the D-pad. Confirm with A, centre or Enter. The A/B setting swaps the two face buttons and their hints. Touch, keyboard arrows and Escape also work. **Recently launched** remembers up to 50 distinct emulator handoffs. It cannot measure playtime. Your search, filter, sort and selected game are saved.

Use **Start → Settings & diagnostics → Quick setup → Add a GameCube game** to select a GameCube `.rvz`, `.iso`, `.gcm` or `.gcz` document with Android’s picker. Repeating the same file opens its existing entry. **Change GC file** replaces or repairs one association. **Remove from library** leaves your original file alone. **Change game display** remembers the preferred destination for that game. **Play in Dolphin** sends the original document and temporary read access to official Dolphin. Check the format table above before importing.

For Nintendo DS, open your game first in the [GitHub build of WatermelonDS](https://github.com/SapphireRhodonite/WatermelonDS#integration-with-third-party-frontends) so it knows the game and its save location. In Moment use the Nintendo DS picker under **Quick setup** and pick that `.nds` file. **Play in WatermelonDS** gives the emulator control of both panels, including the touch screen. Use **Back → Exit → Exit** and, if the emulator’s library appears, **Back** once more. Your selection and filters return. If you visited Home during play, use Android **Recents → WatermelonDS** to continue the same game. **Open Moment** returns to your library. The GameCube display preference is separate.

On the Thor, exiting WatermelonDS after resuming from Recents can leave the wallpaper visible. If Moment is your Home app, press **Home → Open Moment**. With a different launcher, open Moment from its icon. You should return to the same game details.

Choose **Library folder → Choose library folder** during setup. In Android Files choose the folder containing your games, including any platform subfolders. Grant access only to the intended collection. Moment reads the entire tree, keeps manual matches and lists uncertain files under **Needs review**. It checks again about a second after opening and coalesces foreground refreshes for 15 seconds. **Rescan** checks immediately. Reconnect lost access with **Reselect folder**. Use **Change folder** to select a larger root. Entries outside it retain their preferences as missing. **Disconnect folder** forgets folder-only entries after confirmation.

**Diagnostics → Emulator settings** lists recommended targets. Open the same setting on a game to override a compatible choice or return to its platform default. Discovery alone is not proof that the game can launch.

In **Edit details**, set a title and description, or choose a still image. Moment keeps a small private preview. **Clear → Save** restores the filename or removes the description. **Remove artwork** restores the linked cover or a fallback. Keep an eye on the filename when two display titles match.

During Dolphin gameplay, Moment's other screen is a **companion view only**. Touch and swipes there leave controller focus on the game. Use Dolphin’s normal **Back → Exit Emulation** action to return to the same selection and working controls.

If you reopen Moment while a game is still on the primary screen, choose **Return to Dolphin**. For a game on the other panel, Moment restores the companion and sends controls back to the game. To pick another title, exit the current one in Dolphin first. Android Recents can show two cards labelled Moment. Use the game thumbnail or reopen Moment from its icon.

## Optional Android Home

**Diagnostics → Apps & Home** opens a separate dashboard. Open Moment resumes your task. All apps lists launchable apps on the current Android profile. You can also open Android Settings or Home settings, even if the library cannot load. The dashboard leaves the secondary Home screen to the device. Opening the library restores your chosen screen roles.

To try Home mode, choose **Set as Home**. That adds Moment to Android’s list of launchers. Select Moment in the system prompt to change your default. Cancel keeps the current default. Use **Home settings** to change back at any time. You can also open Android Settings from the notification shade and go to **Apps → Default apps → Home app**.

During a Moment-launched Dolphin session, open Home on the primary screen and choose **Return to Dolphin**. On the Thor, a Home key while playing on the second panel can open the device’s own secondary launcher. Use the primary screen’s Home gesture to reach the Moment dashboard. Use Dolphin’s normal Exit action to finish playing. Home may pause a game or leave it visible on the other screen. The passive companion does not report whether emulation is paused.

## Optional RoMM connection

Use **Diagnostics → RoMM connection**. Enter the base address and a RoMM API token with read permissions for your account, platforms and games. Use **Check and save**. If you omit the protocol, choose HTTPS or, for a private IPv4 address, explicitly approve HTTP. Moment never tries HTTP automatically. **Change connection** checks a replacement before saving it. **Sign out** forgets this device's connection. Revoke an exposed token on the server.

Prefer trusted HTTPS. For an isolated private LAN, you can explicitly enable HTTP for a private IPv4 address. Anyone able to inspect or modify that traffic can read the token or change the responses. Android 17 may ask for Nearby devices access for a local server. The Android Keystore protects the saved connection on this device. The token is never included in the app build. A failed check leaves the local library available.

Choose **Select → RoMM**. Moment refreshes on open and wake. While you browse, Moment checks for changes about every 20 seconds and periodically reloads the catalogue to catch older edits. It pauses checks during transfers, menus and sleep. No extra server setup is needed. **Start → Refresh** retries manually. A failed or interrupted refresh keeps the last complete catalogue available. Use **Select → Search** for title, filename, system, genre, developer or region. Cycle platforms with L1/R1 and change **All sources** under View to narrow results. Check the actual edition in Details. Signing out removes the cached catalogue from this device.

Moment Home offers **Browse RoMM** when a catalogue is configured and Dolphin is inactive. This shortcut opens the regular browser. It leaves edits, pickers and active games alone. Online details try a larger cover and can fall back to the thumbnail. Artwork requests start without credentials. A 401 or 403 can trigger a retry with the saved token only for the matching RoMM asset on your configured server. Redirects are rejected.

Once a refresh succeeds, each platform automatically includes its RoMM games after the local entries. Platform counts distinguish local games from additional RoMM entries. Verified matches appear once. A shared title never merges editions. Server systems without a local equivalent have separate cards. A down arrow marks a download candidate. Open it to verify the edition and destination. An exclamation mark indicates a problem or an entry needing review.

If a refresh fails while browsing, a cached selection stays available for recovery. On Platforms while offline, **Select → Include RoMM** includes the saved catalogue. **Local + RoMM** turns that offline preference off. The dedicated RoMM browser remains available under Select. Favourites includes starred RoMM records for the active account. Installed, Recent and Missing use local entries.

On a supported RoMM entry choose **Link local game**, review the local filename and select **Compare and link**. Moment compares the same system, file type, size and full file SHA-1 before saving the link. This can take a few seconds. Local title, notes, artwork and favourites take priority. RoMM search also matches your linked title. If you haven't chosen artwork, a verified game can use its saved RoMM cover on your shelf and while playing. This works offline. Unlinking, signing out or clearing the cached cover brings back the disc or cartridge. Use **Play** from the linked entry even offline. If the game changes, Moment stops the handoff and asks you to check the association. **Unlink** keeps both files and the local library. Signing in to the same server and account again can restore those links after refresh.

### Fill in missing artwork and descriptions

After a scan, **Download metadata from RoMM?** offers three choices. **Download metadata** checks the current matches once. **Always download** also checks new games on later scans for this folder and RoMM account. It applies to covers and descriptions only. **Not now** skips the check. To restore the prompt, choose **Start → Library folder → Ask before downloading metadata**.

### Download one game

On a compatible remote game choose **Download**. Review the edition, size and destination. Choose or reselect the library root if Android needs permission. Check the system folder and filename, then explicitly select **Save to** followed by that system. Backing out before confirmation leaves the queue unchanged. Moment keeps game data under the selected root and media under `downloaded_media`. Allow 256 MiB spare. Existing files are protected.

**Start → Downloads** shows up to two running jobs and twelve waiting. Back keeps the transfer running. Cancel an active item there. For a stopped attempt, check the destination, rescan, dismiss the attempt and review again. Only remove a partial folder if you have verified it is abandoned. Completed folder copies belong to you and survive uninstall. Legacy private copies keep their existing playback and removal controls.

Moment verifies supported single files and supported PlayStation disc sets before publishing them. An eligible Wii U WUA without a RoMM checksum uses its embedded SHA-256 and requires exact byte ranges. A scan discovers completed files. Verified associations can offer Play after access and emulator checks. A matching title alone is insufficient. Check the installed emulator, required core and any owner-supplied firmware separately.

See [troubleshooting](SUPPORT.md) or [return to the README](README.md).
