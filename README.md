# Xiaomi TV setup — Orbit

A Mi TV (MiTV-AXSO0, Android 9) turned into a lighter, phone-like TV: Xiaomi and Google extras are removed, there's a custom ad-free home screen (**Orbit**) with its own light browser (ad blocking, YouTube TV layout), a file browser, and a remote for phones and laptops that can see the screen and control every app. The Android app, **Orbit Remote**, is encrypted and can also show the phone's screen and sound on the TV.

| | |
|---|---|
| TV | MiTV-AXSO0, codename `dangal`, Amlogic TXLX chip (32-bit ARM, `armeabi-v7a`), 1 GB RAM, 720p |
| Android | 9, locked bootloader, no root |
| TV address | `192.168.1.50` is an example; put your TV's in `tv-ip.txt` (ADB port 5555, phone remote ports 8443 and 8080) |
| PC tools | Android SDK at `%LOCALAPPDATA%\Android\Sdk`, Java from Android Studio |

## Quick start

From PowerShell in this folder:

```powershell
.\tv.ps1 connect          # connect to the TV over Wi-Fi
.\tv.ps1 report           # RAM + storage usage -> reports\*.csv
.\tv.ps1 apps             # list all apps -> reports\apps-*.csv
```

**Get the apps:** both are on the [latest release](https://github.com/Mysterious-Owl/orbit-tv/releases/latest), `OrbitTV` for the TV and `OrbitRemote` for the phone. After that they find their own updates ([how to update](docs/orbit.md#updating)).

**Control the TV:**

- **Android phone:** install [Orbit Remote](docs/orbit.md#orbit-remote-phone-app-android), press **Phone** on the Orbit home screen and type the code in the app.
- **Any other phone or laptop:** press **Phone** and scan the QR code, or open the address shown. This works in the browser and is [not encrypted](docs/orbit.md#security).

## What's in this folder

| Path | What it is |
|---|---|
| [tv.ps1](tv.ps1) | PowerShell helper for everything: reports, install/remove apps, switch home screens, restore |
| [removed-apps.txt](removed-apps.txt) | Built-in apps removed from the TV (used by `restore-removed`) |
| [orbit/](orbit/) | Source code of the Orbit app: home screen, browser, files, remote, agent (Android Studio project) |
| [fennec/](fennec/) | The memory config tried with Fennec (not in use) |
| [apks/](apks/) | The first **OrbitRemote** phone app (1.0.0). Newer ones are on the [releases page](https://github.com/Mysterious-Owl/orbit-tv/releases) |
| `reports/` | CSV reports created by `tv.ps1` (not in git) |
| [docs/](docs/) | Documentation (below) |

## Documentation

- [TODO.md](TODO.md): what's done, what's next, and open decisions
- [docs/tv-changes.md](docs/tv-changes.md): every change made to the TV, and how to undo each one
- [docs/tv-ps1.md](docs/tv-ps1.md): reference for every `tv.ps1` command
- [docs/orbit.md](docs/orbit.md): Orbit home, Browser, Files, Agent and the phone/laptop remote (how to use it, how it works, API)
- [docs/troubleshooting.md](docs/troubleshooting.md): common problems and fixes

## Results so far

| | Before | After |
|---|---|---|
| Free RAM (idle, home screen) | ~220 MB | ~400 MB |
| Free storage | 2.2 GB | 3.7 GB |
| Ads / sponsored rows on home | Yes | None |
| Apps starting at boot | 33 | 25 (including Orbit) |
| YouTube in a browser | TV restarted (Firefox/Fennec) | Plays in Orbit Browser, ~310 MB still free |
