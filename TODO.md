# TODO: Xiaomi TV / Orbit

Status as of 1 Jan 2027. `[x]` done, `[ ]` to do, `[?]` needs a decision or a check.

## Done

- [x] ADB over Wi-Fi to the TV (`192.168.1.50:5555`)
- [x] `tv.ps1` helper: RAM/storage/apps CSV reports, install/uninstall/restore commands
- [x] Debloat: PatchWall, Mi TV+, Xiaomi updater, Google TV home disabled; ~30 apps removed (see [docs/tv-changes.md](docs/tv-changes.md))
- [x] Level 1 RAM cleanup: TTS, partner setup, Play Store, Chromecast, Google TV phone-remote service removed (MemAvailable ~525 MB)
- [x] Animations 0.5×
- [x] LocalSend installed
- [x] Orbit 0.3.0: Orbit Browser, Orbit Files, Orbit Agent, new phone/laptop remote
- [x] **Orbit** home screen: clock, favourites, all apps, app options, settings, Back does nothing on home
- [x] Orbit starts on top of Live TV after power-on (setting)
- [x] Phone remote web page: remote, type, apps, send files, PIN + lockout
- [x] Orbit clock screensaver after 15 min (replaces the removed Google screensaver)
- [x] Inputs: signal scan of HDMI 1–3 / AV, Sources row with live inputs, Inputs dialog, switching works (AV tested); inputs in the phone remote
- [x] Local docs: README, docs/tv-changes, tv-ps1, orbit, troubleshooting

## 1. Browser: Orbit Browser (decided 20 Dec)

- [x] Firefox, then Fennec + uBlock Origin + trimmed config: both **restarted the TV** (Gecko needs more than 1 GB). Fennec uninstalled
- [x] **Orbit Browser** on the TV's WebView: laptop-style arrow cursor on the arrows, OK = click, edge scrolling, bookmarks, start page
- [x] YouTube TV layout (`youtube.com/tv`) in TV mode: arrows go straight to YouTube. Tested: video plays, ~310 MB still free
- [x] Ad blocking: ~2,000 ad hosts (weekly list) + YouTube ad script
- [x] Memory guard: page stops below 75 MB free (no more TV restarts)
- [x] Own process; closes itself when you leave it (no background RAM)
- [x] Links from the phone (YouTube too) open in Orbit Browser (setting)
- [x] YouTube ads checked (21 Dec): no video ads in 4 videos. Fixed: YouTube TV loads its data with `xhr.responseType='json'`, which skipped the script, so the home page showed a "Sponsored" banner; now removed (log: `adb logcat -s OrbitYT`)
- [x] Laptop-style arrow cursor
- [x] Home: **YouTube** tile = YouTube TV layout in Orbit Browser (ad-free), in favourites where the app was; the real app is now **YouTube app**, last in favourites (installed 21 Dec, not yet looked at on screen)
- [x] Typing into a page with the TV's own keyboard checked (1 Jan): Enter submits and does not click
- [x] Plain `http://` pages open too (1 Jan), e.g. router settings. Typed addresses still try `https` first

## 2. Orbit Files (replaces both Gallery apps)

- [x] One **Files** screen: Received, Photos, Videos, Music, TV storage, USB drives
- [x] Photo viewer, video/music player, APK install, open other files
- [x] Delete with confirmation; Received newest first with size/date
- [x] Gallery apps hidden from All apps (can be shown again in Settings)
- [x] Tried on the TV with the remote (1 Jan). Fixed: Files did not open from the home screen at all, and opening a folder moved the highlight to the sidebar

## 3. Remote additions

- [x] **Running apps** with RAM per app, **Close** button (needs Agent)
- [x] **Clear RAM** (Agent: closes background apps; without Agent: basic cleanup)
- [x] **Storage**: free/used, Received folder size, biggest apps (Agent)
- [x] **File manager**: browse TV storage/Received/USB, previews, open on TV, download, delete, upload into any folder. Tested over the API
- [x] **Touchpad** tab for Orbit Browser

## 4. Laptop mode

- [x] Wide layout: sidebar + live screen view next to the chosen tab
- [x] Keyboard shortcuts + **Type mode** (letters go straight to the TV)
- [x] Drag-and-drop files onto the page

## 5. Orbit Agent + screen view

- [x] Decided: OK to approve the ADB popup and keep wireless ADB on
- [x] Agent built: Orbit connects to the TV's own ADB (127.0.0.1:5555)
- [x] Screen view (~1 fps screenshots), tap and swipe on it
- [x] Real key presses in every app through the Agent
- [x] "Allow USB debugging" accepted; Agent connects. Tested: running apps (~1 s), screen view (~1 s per picture)
- [x] Fixed: screen view crashed Orbit (native `copyPixelsFromBuffer` SIGSEGV), which made the remote unreachable. Now converted in Kotlin
- [x] TV input services (`com.droidlogic.*`) protected from Close / Clear RAM
- [x] Key delay measured: `input keyevent` takes **1.4-1.9 s** per key on this TV
- [x] Faster keys built and installed: arrows/OK/Back/Home/Menu/media keys are written straight into the TV's remote receiver (`/dev/input/event0`, codes from its key layout); others still use `input keyevent`. `sendevent` test: key arrives normally.
- [x] Faster keys in the YouTube app checked (1 Jan): 67-94 ms per key. Clear RAM there freed ~80 MB and left YouTube open

## 6. Orbit Remote phone app

- [x] Android app (`orbit/remote`, ~60 KB): finds the TV (mDNS + network scan), pairing with a code from the TV, the remote page inside
- [x] Phone volume buttons control the TV; Share → Send to TV (links, photos, files); notification remote
- [x] Download link on the remote page (Android phones) and in Received files
- [x] Installed and used on the Galaxy S25 (works on the 5 GHz network too)
- [x] LocalSend uninstalled from the TV (20 Dec): Send to TV / Files tab replace it
- [x] Touchpad tab reworked (address bar / start page / YouTube buttons, Type + Enter), swipe between tabs, landscape + speed for the screen view, Files bar + media player with playlists
- [ ] Install 1.2.0 on the second phone: from the [latest release](https://github.com/Mysterious-Owl/orbit-tv/releases/latest), or System → **Get the app** on the TV's page

## 7. Screen sharing

- [x] **Phone → TV** (Screen tab → Share): H.264 video + AAC sound to the TV (encrypted, paired phones only), fits portrait/landscape, Stop from the page, notification or TV Back
- [x] Copes with slow Wi-Fi: drops frames and lowers quality when the link backs up, raises it again when clear. Smoother with the phone on 5 GHz
- [ ] Check the picture and sound on the TV during a longer share (adb screenshots can't capture the video layer)
- [ ] **Laptop → TV: parked** (21 Dec). Plan: browser screen capture needs HTTPS or a Chrome flag, then WebRTC to a TV receiver

## 8. Security, speed and size (1.2.0, 1 Jan 2027)

- [x] Phone app encrypted with the TV's own certificate; paired phones moved over without a new code
- [x] Setting to turn the unencrypted browser remote off
- [x] Checked on the TV and the S25: remote, apps, screen view, files, upload, download, volume keys, forget + pair again
- [x] Phone's screen shared to the TV from the new app (S25, 1 Jan)
- [x] Released as [1.2.0](https://github.com/Mysterious-Owl/orbit-tv/releases/tag/v1.2.0); docs updated
- [ ] Left open: **ADB port 5555** is open to the Wi-Fi while the Agent is used (see docs/orbit.md, Orbit Agent)

## Open questions / checks

- [?] **TV drops off Wi-Fi** for 1–2 minutes, 4 times on 20 Dec (19:30–20:20), and went silent for 20 s during a screen share. The TV's chip is a **Realtek RTL8723DS: 2.4 GHz only** (can't use the 5 GHz network), sharing its antenna with Bluetooth. Best fix: **a network cable** (the TV has an Ethernet port). Else: fixed IP for the TV, router reboot/firmware, turn off "band steering" on the 2.4 GHz network
- [x] Physical remote and mic button work after the Level 1 removals (confirmed 20 Dec)
- [ ] Test USB drive detection with a real pen drive
- [ ] Level 2 ("Google-free": remove Google Play services/Assistant) is **not planned**; it would break the mic button
- [x] **Root: not planned.** No known method for `dangal` / T962X, locked bootloader + verified boot, Xiaomi provides no root, and a failed attempt could leave the TV unable to start. The Orbit Agent (section 5) covers most of what root would have given us (app control, closing apps, Clear RAM)
- [?] "Remove default boot": the Mi logo / boot animation needs root (not possible). Live TV opening at boot is **kept on purpose** (decided 20 Dec): Live TV first, Orbit on top ~3 s later
- [ ] Update the docs after each section
