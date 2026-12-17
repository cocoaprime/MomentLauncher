# Security policy

## Report a vulnerability privately

Use **Security → Report a vulnerability** on [Moment’s GitHub repository](https://github.com/cocoaprime/MomentLauncher/security) if available. If the button is missing, open an issue titled **Private security contact requested** with no technical details. Wait for the maintainer to arrange a private channel.

Keep vulnerabilities out of public issues, pull requests and screenshots. In the private report include the affected Moment version, Android version, prerequisites, observed impact and a minimal reproduction with dummy data. Explain whether the issue involves a local file, a RoMM server, an external emulator or an app update.

If a credential has already been exposed, revoke it at its source. Removing a saved token from a device does not revoke it on the server.

## Protect your installation

Starting with 0.21.0, the production package is `com.cocoaprime.moment.launcher`. The SHA-256 fingerprint of the signing certificate is

```text
3293947B4A07A10B841F56876D056001B7C62EFC86BB4B9B4A22B076F7955F1D
```

You can check it with `apksigner verify --print-certs Moment-0.21.1.apk`. The certificate fingerprint identifies the signer. The separate APK checksum changes with each release.

- Download APKs from [Moment releases](https://github.com/cocoaprime/MomentLauncher/releases). If verification fails, stop and retain the installed app.
- Prefer HTTPS for RoMM. Opting into HTTP on a private network exposes requests and credentials to anyone who can observe that traffic.
- Grant access only to your intended games folder. Keep signing material, server credentials, firmware and unrelated personal files outside it.

Check the latest stable release when reporting an issue. Include the exact tag for a prerelease. No support lifetime or response deadline has been set.
