# tiedun 铁盾

[中文](README.md) | **English**

Android device protection and emergency response tool. When the device is taken over by a lockscreen program or accessibility-service abuse, a **physical key combination** instantly opens the handling console, forces fullscreen interception, and stops, disables, or uninstalls the offending component via Shizuku / root. Built-in blacklist shield, root keeper, and accessibility locking support long-running protection on managed devices.

## How it works

```
Accessibility service watches foreground switches + volume key combo (hold volume-down / 4 quick presses)
  → opens the fullscreen handling console
  → resolves the current top package via accessibility / root channel
  → safety checks (blacklist, whitelist, critical system packages)
  → executes via Shizuku/root: am force-stop -> pm disable-user (or pm uninstall)
  → optional continuous suppression: force-stop every 2s to block auto-restarts
```

## Features

| Capability | Description |
|------|------|
| Blacklist shield | Watches foreground apps; a blacklist hit raises a warning and offers handling |
| Whitelist protection | Launcher, input method, critical components and user whitelist are never touched |
| Emergency handling | Force-stop / disable / uninstall, each behind a confirmation |
| Continuous suppression | Optional always-on; opening the console starts it; force-stop every 2s |
| Root keeper | Root daemon samples the foreground window and can re-lock this app's accessibility service |
| Shizuku channel | Runs the fixed command set through Shizuku when no root is available |
| Escape trigger | Hold volume-down 1.5s or press the volume key 4 times within 1.5s |
| Runtime hardening | Foreground service, boot recovery, battery-optimization guidance, crash logging |

## Triggering

Target identification requires the accessibility service. The package name is only kept when the target app is in the foreground at trigger time. System settings, launcher, system components and IME windows clear the previous target; the console itself never overwrites it. Records expire after 2 minutes to prevent acting on stale targets. The key trigger only opens a manual confirmation console — it never uninstalls or disables anything by itself.

Before execution the target package, capture recency, user whitelist, default launcher and current IME are re-verified; any change or expiry stops the operation. Command failure markers, incomplete output reads, or timeouts are never reported as success; disable and uninstall additionally require the package manager's success receipt. If a Shizuku command was sent but its result is unknown, root is never used to repeat it.

| Trigger | Action |
|------|------|
| Hold volume-down | 1.5s hold opens the console |
| Rapid volume presses | 4 presses within 1.5s open the console |

## Handling actions

| Action | Command | System-app protection |
|------|------|--------------|
| Force-stop | am force-stop | allowed with a warning |
| Disable | pm disable-user --user 0 | blocked by blacklist |
| Uninstall | pm uninstall --user 0 | blocked by blacklist; returns to launcher on success |
| Continuous suppression | force-stop every 2s | blocked by blacklist |

A successful uninstall shows a message and returns to the launcher; a failure shows "removal may have failed", with the choice to return or retry.

## Build

```bash
gradle :app:assembleDebug
gradle :app:testDebugUnitTest
```

## Dependencies and license

- Licensed under the **Mulan Permissive Software License, Version 2 (MulanPSL-2.0)**; see [LICENSE](LICENSE).
- The only third-party project introduced: [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku) (Apache-2.0, privileged command channel, included as a dependency); the full license text is in [NOTICE](NOTICE).
- Transitive dependencies (AndroidX / Material / Kotlin / Coroutines, etc.) are itemized in [docs/DEPENDENCY_LICENSES.md](docs/DEPENDENCY_LICENSES.md).
- Distributing the APK requires providing its corresponding source version, `LICENSE`, `NOTICE`, and `THIRD_PARTY_NOTICES.md`.
- The APK embeds license and source-access materials under `assets/license/`; third-party license materials live in [third_party/](third_party/).

## Design notes

The project is an original implementation: UI, icons, copy and code structure are independently designed; no third-party source code was copied.

Safety boundaries:

- Critical system components, the default launcher, the input method, Shizuku and this tool itself are never handled.
- Root accessibility locking only takes effect when explicitly enabled; it can be turned off at any time and never blocks uninstalling.
- Target profiles and scores are advisory only and are not virus verdicts.

---

Released under MulanPSL-2.0. Modifications and extensions are welcome; keep the copyright notice, annotate changes, and follow [LICENSE](LICENSE) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
