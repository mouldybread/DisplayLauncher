# Security Policy

## Supported versions

Only the latest release receives security fixes.

## Reporting a vulnerability

Please report vulnerabilities privately through GitHub:
**Security** tab > **Report a vulnerability**
(https://github.com/mouldybread/DisplayLauncher/security/advisories/new).

Do not open a public issue for security problems.

Include the app version, device and Android version, steps to reproduce, and the impact you expect.

I aim to acknowledge reports within 7 days and will credit reporters in the fix unless you prefer otherwise.

## Scope

In scope: the app, its web server on port 9091, how it stores the access code, sessions and settings, and the release build and signing process.
Out of scope: issues that need an already-compromised device, and the behavior of the Android system's own package installer dialogs.

## Web interface and API

The web server asks for a 6-digit access code, which is shown in the settings overlay on the device. Remote APK install and uninstall are a separate setting that is off by default. It can be changed in the settings overlay on the device or, with the access code, from the web interface (`POST /api/remote-install`). [API.md](API.md) describes the authentication, the rate limits and the request checks (Host, Origin and request size).

Reports about these are especially useful:

- Ways to use the web interface or API without the access code, or to get around the lockouts.
- Cross-site requests or DNS rebinding that get past the Host and Origin checks.
- Ways to install or uninstall packages while **Remote install** is off, including through `/api/launch-intent`.
- Anything that reveals the access code or a session cookie, including through logs, backups or error messages.

Known limitations that are already documented:

- The server uses plain HTTP, so someone who can watch the local network can read the access code and the session cookie.
- A 6-digit code behind a rate limit slows guessing but does not stop an attacker who can watch the traffic.
- Any app on the device can reach the server on `127.0.0.1`; it still needs the code.

Use the web interface only on a network you trust, and turn the web server off in the settings overlay when you do not need it.
