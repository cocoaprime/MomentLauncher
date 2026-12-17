# Contributing to Moment

Useful contributions include a repeatable handheld bug, a correction to the [format table](GUIDE.md#platform-support), a controller navigation fix or a test for an unusual file layout. Please read the [code of conduct](CODE_OF_CONDUCT.md) first.

## Before you start

Contributions to Moment are distributed under [GPL-3.0-or-later](LICENSE). Submit only material you have permission to contribute and retain applicable copyright and licence notices.

Search [issues](https://github.com/cocoaprime/MomentLauncher/issues) and describe the user experience you want to improve. Discuss broad changes such as a new emulator integration before investing in a large patch. Follow [SECURITY.md](SECURITY.md) for vulnerabilities.

## Build a debug copy

Open the repository in Android Studio with Android SDK Platform 37 installed. The minimum device version is Android 11 (API 30). Use the supplied Gradle wrapper and the Java 25 daemon specified by the project. Keep your SDK location in the ignored `local.properties` file.

From the root on Windows, run

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

On macOS or Linux use `./gradlew` with the same tasks. The debug APK is under `app/build/outputs/apk/debug/`. Use a disposable emulator or test device. A locally signed build can conflict with the installed app. Preserve your regular installation and its data.

For an unsigned release APK use `./gradlew :app:assembleRelease`. The output is in `app/build/outputs/apk/release/`. Use your own signing key for personal distributions. The official signing key stays outside the source tree. If you maintain a fork, give it a distinct application ID and label, and change or remove the official updater feed. See [branding guidance](BRANDING.md).

## Check the change

- Describe the starting state, input and expected result. Include a regression test when the project’s test sources are available. Report which checks you actually ran.
- For navigation, try touch and a controller. Check focus after Back, cancelling a picker and returning from a game. On dual screens, swap roles and confirm both screens still refer to the same game.
- For file discovery, use synthetic fixtures. Verify that a cancelled or partial scan preserves existing entries. Distinguish a recognized file, a launched emulator and a game that actually played.
- For networking, use a test account and redact all credentials. Check offline recovery. Keep GitHub update requests independent of RoMM authentication.

## Send a pull request

Use a topic branch and keep the change focused. Explain the user-visible result, evidence and remaining risks. Update the guide if labels or controls change. Review the diff for personal paths, addresses, tokens, signing keys and generated files. Exclude game data, BIOS files and copyrighted assets you cannot distribute.
