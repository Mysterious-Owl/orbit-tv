# Changes made to the TV

Everything below was done over ADB from the PC. Nothing needed root, and **every change can be undone**. The factory firmware is untouched, so a factory reset (Settings → Device Preferences → About → Reset) puts everything back as it was.

## 1. Developer setup

| Change | Undo |
|---|---|
| Developer options turned on; USB debugging on | Settings → Device Preferences → Developer options → off |
| PC authorised for ADB ("Always allow from this computer") | Developer options → Revoke USB debugging authorisations |

## 2. Disabled apps (still installed, switched off)

| Package | What it is | Why |
|---|---|---|
| `com.mitv.tvhome.atv` | PatchWall (Xiaomi home screen) | ~78 MB RAM, ads |
| `com.mitv.tvhome.mitvplus` | Mi TV+ | Not used |
| `com.xiaomi.mitv.updateservice` | Xiaomi firmware updater | ~35 MB RAM |
| `com.google.android.tvlauncher` | Google TV home screen | Replaced by Orbit; had sponsored rows and a Shop tab that can't be turned off |
| `com.mitv.gallery`, `com.android.gallery3d` | The two Gallery apps | Started by themselves in the background (media scans, app updates); Orbit Files replaces them |

Undo all: `.\tv.ps1 restore`. Undo one: `.\tv.ps1 enable <package>`.

> The firmware updater is off, so the TV won't get Xiaomi updates. Turn it back on with `.\tv.ps1 enable com.xiaomi.mitv.updateservice` before checking for an update.

## 3. Fully uninstalled apps (store apps)

These were installed from the store and were removed completely. Reinstall from the Play Store if needed.

- MX Player (`com.mxtech.videoplayer.television`)
- JioCinema (`com.jio.media.stb.ondemand`)
- SonyLIV (`com.sonyliv`)
- JioHotstar (`in.startv.hotstar`)

## 4. Built-in apps removed for the user

These are removed with `pm uninstall -k --user 0`. The original copy stays in the protected system partition, so this saves RAM and startup time, but not storage. The full list is in [removed-apps.txt](../removed-apps.txt).

| Package | What it is |
|---|---|
| `com.netflix.ninja` | Netflix |
| `com.amazon.amazonvideo.livingroom` | Prime Video |
| `com.miui.tv.analytics` | Xiaomi usage tracking |
| `com.xiaomi.statistic` | Xiaomi statistics |
| `com.google.android.play.games` | Play Games |
| `com.google.android.videos` | Google Play Movies |
| `com.google.android.leanbacklauncher` + `.recommendations` | Old Android TV home screen |
| `com.google.android.feedback` | Google feedback |
| `com.google.android.tv.bugreportsender` | Bug report sender |
| `com.xiaomi.mitv.handbook` | Mi TV manual |
| `com.xiaomi.mimusic2` | Mi Music |
| `com.xiaomo.tv.milegal`, `com.xm.webcontent` | Xiaomi legal / web pages |
| `com.mitv.dream` | Xiaomi screensaver |
| `com.android.camera2` | Camera app (the TV has no camera) |
| `com.google.android.marvin.talkback` | TalkBack screen reader |
| `com.google.android.tvrecommendations` | Home screen recommendations |
| `com.google.android.tungsten.setupwraith` | Setup wizard (needed again only after a factory reset) |
| `com.xiaomi.mitv.smartshare`, `com.mitv.milinkservice` | Xiaomi screen-share (Chromecast still works) |
| `com.google.android.youtube.tvmusic` | YouTube Music |
| `com.google.android.backdrop` | Google photo screensaver |
| `com.google.android.tts` | Google text-to-speech |
| `com.google.android.partnersetup` | Google partner setup |
| `com.android.vending` | **Play Store** (and its background auto-updates). Install apps with `.\tv.ps1 install` or Orbit's Send tab instead |
| `com.google.android.apps.mediashell` | **Chromecast built-in** (casting from phone apps no longer works) |
| `com.google.android.tv.remote.service` | Google TV *phone* remote service. The physical remote is not affected |

Undo all: `.\tv.ps1 restore-removed`. Undo one: `.\tv.ps1 reinstall <package>`.

**Kept on purpose:** Google Play services (`gms`, `gsf`; needed by Assistant and the remote's mic button), keyboard, TV settings, `com.droidlogic.*`, `mitv.service`, `xiaomi.tvservice`, TV audio, screen mirroring (`wfdsinkhelperservice`), Google Assistant (`katniss`, for the mic button). Removing these can break the TV or features in use.

**Firefox and Fennec removed (20 Dec):** both restarted the TV by using up the RAM (see [orbit.md](orbit.md#browser-on-1-gb-ram)). Firefox was uninstalled first. Fennec 162 (F-Droid) was then tried with a trimmed GeckoView config (`/data/local/tmp/org.mozilla.fennec_fdroid-geckoview-config.yaml`, set as debug app). It was uninstalled too, and the config file and debug-app setting were removed (`am clear-debug-app`). Orbit Browser replaces them.

**Storage cleanup (20 Dec):** removed apps had been uninstalled with `-k`, so their downloaded updates (`/data/app/...`) and data stayed on the TV. For every app in `removed-apps.txt` (except the old Google launcher): updates removed (`pm uninstall <pkg>`, which reverts to the factory copy in the read-only system area), data deleted (`install-existing` + `pm uninstall --user 0` without `-k`), and all app caches trimmed (`pm trim-caches`). Free space went from 2.9 GB to 3.7 GB (**+719 MB**). The apps stay removed. **Note:** `restore-removed` / `reinstall` now bring back the original factory versions, and without the Play Store they can't update, so old apps like Netflix may need a newer APK.

## 5. Installed apps

| App | Version | Source |
|---|---|---|
| Orbit (home, Browser, Files, remote, Agent, screensaver, inputs) | 0.3.0 | Built from [orbit/](../orbit/) |
| ~~LocalSend~~ | removed 20 Dec | Replaced by Orbit (Send to TV, Files). Reinstall: `.\tv.ps1 install apks\LocalSend-1.19.1-android-arm32v7.apk` |

## 6. System settings changed

| Setting | Value | Why | Undo |
|---|---|---|---|
| Window / transition / animator animation scale | 0.5× | Snappier menus | Developer options → set back to 1× |
| Home activity | `dev.orbit.launcher/.HomeActivity` | Orbit is the home screen | `.\tv.ps1 google-home` |
| Accessibility service | Orbit phone remote on | Phone remote can press Back/Home, move and type | TV Settings → Accessibility → Orbit phone remote → off |
| Orbit storage permission + "install unknown apps" | Allowed | Receive files and APKs from the phone | App info → Permissions |
| Screensaver (`screensaver_components`) | `dev.orbit.launcher/.ClockDream` (Orbit clock) after 15 min (`screen_off_timeout=900000`) | Google's Backdrop screensaver was removed; with no screensaver the TV went to standby instead | TV Settings → Device Preferences → Screen saver |
| `user_rotation` | 0 (landscape) | Firefox's first-run screens left the TV sideways | Nothing to undo |
| ADB key `orbit@tv` (Orbit Agent) | Trusted once you accept the popup (never accept one you did not expect) | Lets Orbit press keys in every app, close apps, Clear RAM, take screenshots | Settings → Developer options → Revoke USB debugging authorizations (also removes the PC's key) |
| Gallery apps `com.mitv.gallery`, `com.android.gallery3d` | Hidden in Orbit, and disabled (see section 2) | Orbit Files replaces them | `.\tv.ps1 enable <package>`, then Orbit Settings → Hidden apps |

## 7. Known firmware behaviour (not caused by these changes)

- **Live TV opens at power-on.** Xiaomi's system code starts `com.android.tv` at boot. Orbit brings itself to the front about 3 seconds after startup finishes. You can turn this off in Orbit Settings → "After power-on, show".
- **`com.droidlogic.tv.settings` crashes once per boot.** Its Bluetooth auto-pair receiver opens a `BtSetupActivity` that doesn't exist in the firmware. Nothing shows on screen.
