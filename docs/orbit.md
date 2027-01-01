# Orbit: home screen, browser, files and phone/laptop remote

Orbit (`dev.orbit.launcher`, v1.2.0) was built from scratch for this TV in this project. The source is in [orbit/](../orbit/), so everything can be changed: name, colours, layout and features. It replaces the TV's home screen and contains:

- the **home screen** (no ads or recommendations);
- **Orbit Browser**, a light browser with an ad blocker;
- **Orbit Files**, one place for received files, photos, videos, music and USB drives;
- a **remote** for phones and laptops: the encrypted [Orbit Remote](#orbit-remote-phone-app-android) app, or a web page;
- the **Orbit Agent**, which lets Orbit act like a computer connected over ADB.

APK size: ~610 KB, with the phone app inside. RAM: home ~20 MB; the browser only while open (~160–250 MB, freed when you leave it).

## Using it on the TV

- **Top bar:** clock and date, **Inputs**, **Phone** (pairing code), **Settings**.
- **Favourites:** a row of large coloured tiles with your chosen apps. Defaults: YouTube, Browser, Files, Live TV, YouTube app. Anything connected (HDMI/AV with a signal, USB drives) comes at the end of the row.
- **All apps:** every other launchable app, A–Z, 6 per row. Favourites are not repeated here. The two old Gallery apps are turned off and hidden; Files replaces them (to undo, see [tv-changes.md](tv-changes.md#2-disabled-apps-still-installed-switched-off)).
- **App options:** hold **OK** on a tile, or press **Menu**:
  - Add to / Remove from favourites, Move left / right (in Favourites)
  - Hide this app
  - App info
  - Uninstall (store apps only)
- **Back** does nothing on the home screen. **Home** puts the highlight on the first favourite.

### Orbit Browser

A browser built on the TV's own WebView (Chrome 138 engine), made for 1 GB of RAM and a D-pad remote. It replaces Firefox and Fennec, which restarted the TV (see [Browser on 1 GB RAM](#browser-on-1-gb-ram)).

| Remote | In the browser |
|---|---|
| Arrows | Move the mouse cursor. Hold to speed up. Pushing against a screen edge scrolls the page |
| OK | Click. Hold OK and use the arrows to drag (sliders, seek bars) |
| Back | Previous page. Hold Back to close the browser |
| Menu | Type an address (opens the keyboard). In the YouTube TV layout: mouse pointer on / off |
| Play/Pause | Play/pause the video on the page |

- **Top bar:** ← → ⟳ ⌂ (start page), address box, ☆ bookmark, ✕ close.
- **Start page:** YouTube (TV layout), YouTube, Google, Wikipedia and your bookmarks.
- **YouTube TV layout** (`youtube.com/tv`): the big-screen YouTube made for remotes. The browser switches to "TV mode" there: the arrows and OK go straight to YouTube, and Back is YouTube's Back. For a mouse pointer, use the phone's **Touch** tab, or press **Menu** to make the arrows move the pointer (Menu again to go back). Push the pointer past the top or bottom edge to scroll. Hold Back to leave. Uses ~215–245 MB. You can watch as a guest or sign in with your phone (yt.be/activate).
- **Ad blocking:**
  - Requests to ~2,000 ad/tracker sites are blocked: a built-in list plus Peter Lowe's list, updated weekly.
  - On YouTube, a script removes ads from the player data and skips/mutes any ad that still plays.
  - This is not uBlock Origin. Most ads go, but YouTube changes its site often, so ads may come back until the script ([AdBlock.kt](../orbit/app/src/main/java/dev/orbit/launcher/AdBlock.kt), `YouTubeAds`) is updated.
- **Memory guard:** if the TV's free memory drops below 75 MB, the page is stopped with a message. This happens before Android starts killing system processes, which is what restarted the TV with Firefox. Below 120 MB a warning toast appears.
- **Frees its memory:** the browser runs in its own process (`dev.orbit.launcher:browser`) and closes completely when you leave it (Home, another app, screensaver). Open it again within 2 hours and it reopens the last page.
- While a video plays, the screensaver doesn't start.
- Only web pages (`http`, `https`) open, whoever asks. Links to apps (YouTube app, Play Store) stay in the browser.
- **Downloads:** the browser asks before every download, then saves it to `Download/Orbit/`.

**When a page can't load** (for example the TV dropped off Wi-Fi): a full screen says what is wrong, with **Try again** and **Home**. It tries again by itself when the network comes back. Back always leaves it.

### Orbit Files

One screen for everything stored on the TV. It replaces the two Gallery apps (`com.mitv.gallery`, `com.android.gallery3d`).

- **Sections:** Received (files sent from the phone, newest first), Photos, Videos, Music (from Android's media index, including USB), TV storage (all folders), and each USB drive.
- **OK** opens:
  - photos in Orbit's viewer (Left/Right for the previous/next photo, rotation applied);
  - videos and music in Orbit's player (OK = play/pause, Left/Right = −/+10 s);
  - APKs in the installer;
  - other files in any app that can open them.
- **Menu** or hold **OK**: Open / Delete (with confirmation). **Back** goes up a folder, then to the section list.
- USB drives are read-only for apps on Android 9 (no delete).

### Inputs (HDMI, AV, antenna, USB)

- **Connected inputs:** an HDMI or AV input with a signal, or a mounted USB drive, shows as a tile at the end of the favourites. Select it to switch to that input.
- **Inputs button** (top bar): re-checks every input (about 4 s each) and lists all of them; ● means a signal was found.
- **When the check runs:** about 2 s after the home screen opens (at most once every 10 minutes), and whenever you press Inputs.
- **How it works:**
  - The Amlogic services that know cable states are blocked for apps by SELinux.
  - So `InputScanner` tunes each HDMI/AV input in a hidden 1×1 px, muted `TvView` and waits up to 4 s for video.
  - A plugged-in device that's switched off counts as not live.
- **Switching:** HDMI/AV through a passthrough `content://android.media.tv/passthrough/...` link (Live TV app). Antenna opens Live TV. USB opens the Mi media explorer.

### Screensaver

**Orbit clock**: a black screen with a large dimmed clock and date, moving slightly every minute. It starts after **15 minutes** without input; any key wakes the TV. It's set by `.\tv.ps1 orbit-install`.

### Orbit settings

| Setting | What it does |
|---|---|
| 24-hour clock | On / off |
| After power-on, show | **Orbit home** (default): Live TV opens first (Xiaomi firmware), then Orbit comes in front ~3 s later. Or **Live TV** |
| Phone remote | Turns the remote on or off (port 8443 for the phone app, 8080 for web browsers) |
| Remote in web browsers | **On** (default): phones and laptops can use the remote in a browser, unencrypted. **Off**: only the Orbit Remote app, always encrypted. Scanning the code still works, to hand the pairing over to the app |
| Arrow keys and typing | Accessibility service on/off (needed for typing, and for arrows when the Agent is off) |
| Full control (the Orbit Agent) | Connected / Waiting / Not connected; select to connect (see below) |
| Open links from the phone in | **Orbit Browser** (default, YouTube links too) or the matching app |
| Pairing code | **New code** opens the pairing screen. The code is new every time and works only while that screen is open |
| Paired phones | Every paired phone and browser, with **Remove**, and **Remove all** at the end |
| Hidden apps | A switch per hidden app, to show it again |
| App update | Shows whether a newer version is out; select it to check or install (see [Updating](#updating)) |
| Android settings | Opens the TV's normal settings |

## Orbit Agent

Android 9 doesn't let a normal app press keys in other apps, close apps, see what's running or take screenshots. A computer connected over ADB can do all of that. The Agent makes Orbit that computer: it connects to the TV's own ADB service at `127.0.0.1:5555`.

- **One-time setup:**
  1. The first time, the TV shows **"Allow USB debugging?"** with an RSA key named `orbit@tv`.
  2. Tick **Always allow from this computer** and press **OK**.
  3. If the popup was missed: Settings → Phone remote → **Full control** (or the remote's System tab → Connect).
- **Never accept an "Allow USB debugging?" popup you did not expect.** It gives whoever asks full control of the TV: installing apps, reading files, watching the screen. It is expected only right after you install Orbit, tap **Connect**, or connect your own PC. At any other moment choose **Cancel**: someone on the Wi-Fi is trying to connect.
- **Port 5555** (wireless ADB) is open to the whole Wi-Fi while USB debugging is on. Keys you allowed before get in without asking; anything else gets the popup. To shut it, turn off USB debugging in Developer options; Orbit then loses the Agent's features. If you ever allowed a key by mistake: Developer options → **Revoke USB debugging authorisations**, restart the TV, then allow only Orbit and your PC again.
- **Needs:** wireless ADB to stay on (it survives restarts on this TV). The private key is stored in Orbit's private data (`files/agent/`).
- **Gives the remote:**
  - real key presses in every app (YouTube app, players, games);
  - tap/swipe on the screen view;
  - running apps with RAM use;
  - Close app and Clear RAM;
  - app sizes.
- **Safety:**
  - Only fixed commands built into Orbit are run (`input`, `am force-stop`, `am kill-all`, `ps`, `dumpsys`, `screencap`). The remote can't send its own shell commands.
  - Clear RAM never closes the system UI, Google Play services, voice search (mic button), the keyboard or Orbit, and never closes the app on screen.
- Without the Agent everything else still works. Arrows fall back to accessibility, and Clear RAM to Android's basic background cleanup.

## Orbit Remote phone app (Android)

A small Android app (`dev.orbit.remote`, ~60 KB, Android 8+) that wraps the same remote page and adds what only an app can do. Source: [orbit/remote/](../orbit/remote/). APK: `OrbitRemote` on the [latest release](https://github.com/Mysterious-Owl/orbit-tv/releases/latest), next to `OrbitTV` for the TV.

**Install on the phone:**
- Easiest: open the remote page in the phone browser and open **System** → **Get the app** (shown on Android phones; right after a scan it is also offered at the top). The app is inside Orbit itself, built together with it; a file on the TV is never used.
- Then open the downloaded file and allow "install unknown apps" for your browser when asked.

**First start:**
1. The app finds the TV by itself. The TV announces "Orbit TV (MiTV-AXSO0)" on the Wi-Fi; as a fallback, the app tries every address on the network.
2. On the TV open Orbit home → **Phone** and leave it open. Tap the TV in the app and enter the code (the [safest way](#security)). Or without typing: **Scan the code on the TV**, open the link the camera shows, then tap **Open in the app** on the page.
3. After that, the app opens straight into the remote.

**What it adds to the web remote:**

| Feature | How |
|---|---|
| **Phone volume buttons** | Change the TV volume while the app is open |
| **Share to TV** | In any app, Share → **Send to TV**. It shows what will be sent; nothing happens before you tap **Send**. Links open in Orbit Browser (YouTube links too); other text is searched. Photos/videos/files are sent to `Download/Orbit`; a single photo/video/song opens on the TV right away |
| **Notification remote** | Vol −, ⏯, Vol +, Back, Home in the notification shade and lock screen. Switch on/off in System → This phone ("Remote in the notification bar"); on by default |
| **Switch TV** | Tap the TV name at the top right (or System → This phone → Switch TV) to pick another TV or pair again |
| Files tab | Upload uses the phone's file picker; "Download to this device" saves to the phone's Downloads |
| **Share this phone's screen** | Screen tab → **Share** (tick **Sound** to send the phone's sound too). Android asks what to share: pick **Share entire screen**. The TV shows the phone full screen; turn the phone sideways for a full-width picture. Stop: **Stop** on the page, **Stop** in the notification, or Back on the TV remote. Needs Android 10+ for sound. Protected video (Netflix-type) and some banking apps show black |

**Screen sharing and Wi-Fi.** The TV's Wi-Fi chip only does 2.4 GHz. Put the phone on the 5 GHz network (same router) and, if possible, the TV on a network cable. When the Wi-Fi is slow, the phone lowers the picture quality by itself, and the picture may freeze for a moment instead of falling behind. How it works: the phone encodes its screen as H.264 (up to 1280 px, 0.6 to 5 Mbps) and its sound as AAC, and sends both over one encrypted connection to the TV. It opens only for a paired phone. Source: [ScreenShare.kt](../orbit/remote/src/main/java/dev/orbit/remote/ScreenShare.kt) (phone), [Cast.kt](../orbit/app/src/main/java/dev/orbit/launcher/Cast.kt) (TV).

If the TV doesn't answer, the app shows **Try again** / **Choose another TV**. If the phone was removed on the TV, the app asks for a new code. If the router gives the TV a new address, the app finds the TV again without asking (see [Security](#security)).

## Phone and laptop remote

1. Phone/laptop and TV on the same Wi-Fi.
2. On the TV: Orbit → **Phone** → scan the QR code. Or open `http://192.168.1.50:8080` and enter the code shown there. The TV says **Phone connected** and closes the code screen.
3. The phone stays paired until you remove it on the TV (Settings → Phone remote) or tap **Forget this TV** (System tab). A browser remembers the TV by its address, so a new address needs a new scan. Tip: "Add to Home screen" on the phone for an app-like icon.

| Tab | Does |
|---|---|
| **Remote** | The buttons fill the screen, whatever its size, and never scroll: Back, Home, keyboard; arrows + OK with volume and Mute beside them; rewind/play-pause/forward, Menu; YouTube, Browser, Live TV. Hold an arrow or volume to repeat. The keyboard button opens the **Type on the TV** box: Send = replace the text + Enter, Add = append; it stays open until you press the button again. While Orbit's own player plays, its card is at the top (tap the title for position and previous/next/repeat/stop) |
| **Touch** | Top: link/search box + **Open**, then **Address bar** (selects the TV browser's address bar; it gets a blue ring), **Start page** (the browser's home; opens the browser if closed) and **YouTube** (TV layout). Middle: touchpad (move = cursor, tap = click, two fingers = scroll). Bottom: back / forward / reload / close, and a typing box: **Type** puts the text in, **↵** types + Enter (empty box = just Enter). Text goes to the address bar if selected, else the box selected on the page, else (YouTube TV layout and other-site frames) as key presses; with nothing selected on a normal page it opens as a link/search |
| **Screen** | Live picture of the TV; tap = tap on the TV, swipe = swipe. **Landscape** = full-screen sideways view with Back/Home/play/volume on the side (phone Back exits). **Speed**: Normal (~0.9 pictures/s), Fast (~1.7/s, measured), Saver. Needs the Agent. Protected video (Netflix-type) is black |
| **Apps** | Recent apps on the TV; inputs (green dot = signal; tap to switch), favourites and all other apps; tap to open |
| **Files** | Browse TV storage, Received files and USB drives with photo/video previews. Bar at the bottom: path, ← folder above, ↑ upload here, ▶ box = open on the TV after upload (remembered). Tap a file: Play/Open on the TV, Download to this device, Delete. **Playlists:** tap the circles next to videos/songs (numbers = play order), set repeat (off / all / one) and shuffle, then **Play**; or **Play all** for the folder. While something plays, a player card shows title, position and ⏮ ⏯ ⏭ repeat ⏹. On the TV remote: OK = pause, ←/→ = 10 s, ↑/↓ = previous/next |
| **System** | Free memory and **Clear RAM**; running apps with MB and **Close**; storage (free space, Received folder size); biggest apps. Full control status + Connect. **Forget this TV**. In the phone app: notification remote switch and Switch TV |

**Swipe left/right** anywhere (not on the touchpad, the TV picture or a text box) to move to the next/previous tab. Buttons outside the D-pad press on release, so a swipe across them presses nothing.

**Laptop mode** (window wider than 1000 px):
- The tabs move to a sidebar, and the live screen view stays on the right next to the chosen tab.
- **Keyboard:** arrows, Enter = OK, Esc/Backspace = Back, H or Home = Home, Space = play/pause, +/− = volume, M = mute. (Laptop mode only, so typing on a phone never presses TV keys.)
- **Type mode** (button in the Remote tab): letters go straight to the TV's selected text box. Esc stops.
- **Drag files** anywhere onto the page to send them.

### Limits

- Without the Agent, arrows only work in normal Android apps (accessibility focus), not in YouTube/players/games.
- Screen view is about 1 frame per second (each frame is a full screenshot on a slow CPU).
- Typing needs a text box selected on the TV first.

### Security

- **The phone app is encrypted.** Keys, typed text, files, the TV picture and screen sharing go over TLS 1.2 or newer. The TV makes its own certificate; the app accepts that one and no other, and has no way back to an unencrypted connection. Once an app has used its token this way, the TV refuses the same token on the plain port.
- **Web browsers are not encrypted.** Browsers don't accept a certificate the TV made itself, so the remote page at port 8080 uses plain HTTP. Someone on your Wi-Fi with the right tools can read that, including the browser's token, and then use the remote as that browser. If you only use the app: Settings → Phone remote → **Remote in web browsers** → off, and remove old browsers under Paired phones.
- **Safest way to pair:** type the code in the Orbit Remote app. Scanning opens the page in a browser first, which is unencrypted for that moment. Even in the app, the very first pairing trusts the TV that answers at that address; someone who takes over the Wi-Fi in those seconds could step in between. Pair at home, not on a network you don't trust.
- **Pairing code:** 6 digits, accepted only while the pairing screen is open on the TV. It is new every time, works once and lasts 5 minutes (then a new one shows). After 5 wrong tries the screen must be opened again.
- **Paired phones:** each phone and browser gets its own long random token. The TV keeps only a hash of it. Wrong codes or tokens from others never lock out a paired phone. Remove one phone, or all, in Settings → Phone remote. A phone app that was opened from the browser page (**Open in the app**) is removed together with that browser.
- **The phone checks the TV first:** with the secret from pairing, the TV vouches for its certificate (HMAC over a random number, the TV's address, port and certificate). Another device at the same address fails, and the app sends it nothing. This also finds the TV again after its address changed.
- The token travels in a header, never in an address. Downloads use a link that works for that one file, for 10 minutes.
- **Limits:** a connection without a valid token gets 5 s of silence and 15 s in total, at most 50 header lines (16 KB), and 12 at a time per device. Idle connections can't keep paired phones out. Shared-screen packets have a maximum size per kind.
- **Other web pages** can't use the remote: calls that name another page as their origin are refused, pairing works only through the TV's address (not a name that points at it), and the remote page may load nothing from elsewhere.
- **Updates** are installed only from this project's GitHub releases, with a matching checksum, and Android accepts them only when signed with the same key. That key is `%USERPROFILE%\.android\debug.keystore` on the PC that builds Orbit: whoever has it can make updates, so keep it private and backed up.
- File access is limited to `/storage` (TV storage and USB). Paths like `../` are refused.
- Unexpected "Allow USB debugging?" popups and port 5555: see [Orbit Agent](#orbit-agent).

## How it works

The TV app also announces itself on the Wi-Fi as `_orbit._tcp` (mDNS) on port 8080. There the phone app asks who it is (`/api/ping`); everything else it does goes to port 8443 over HTTPS.

```
orbit/remote/                      Orbit Remote phone app: ConnectActivity (find + pair), RemoteActivity (remote page),
                                   ShareActivity (Send to TV), QuickRemote (notification), Tv.kt (address, token, HTTPS), DownloadService (files from the TV)
orbit/shared/src/                  Used by both apps: Proof.kt (is this my TV?), Pin.kt (accepts only its certificate), Updates.kt
orbit/app/src/main/
├── AndroidManifest.xml            Activities, services, receivers, FileProvider, internal permission
├── assets/remote.html             The phone/laptop remote page (single file, no dependencies; also used by the phone app)
├── java/dev/orbit/launcher/
│   ├── HomeActivity.kt            Home screen: clock, favourites, app grid, options menu
│   ├── PairActivity.kt            Full-screen pairing: QR code, address, code
│   ├── AppAdapter.kt              Big tiles and grid tiles (focus zoom, OK = open, hold OK / Menu = options)
│   ├── Apps.kt                    App list (+ Orbit's Browser/Files), Prefs, Net (LAN IP)
│   ├── SettingsActivity.kt        Orbit settings screen
│   ├── BrowserActivity.kt         Orbit Browser (own process): cursor, TV mode, memory guard
│   ├── OfflinePanel.kt            "Not connected to Wi-Fi" screen in the browser, tries again by itself
│   ├── BrowserLink.kt             Commands between the remote server and the browser process
│   ├── AdBlock.kt                 Host blocklist + YouTube ad script
│   ├── FilesActivity.kt           Orbit Files
│   ├── ViewerActivity.kt          Photo viewer
│   ├── PlayerActivity.kt          Video/music player
│   ├── Files.kt                   Safe file access, media index, thumbnails, open
│   ├── Agent.kt                   ADB client to 127.0.0.1:5555 (RSA auth, shell streams)
│   ├── TvSystem.kt                Running apps, Close/Clear RAM, storage, screenshot, key/tap
│   ├── RemoteService.kt           Foreground service: web server, starts the Agent
│   ├── HttpServer.kt              Small HTTP/HTTPS server (plain sockets, 6 requests at a time)
│   ├── RemoteServer.kt            What the remote can do: the /api calls
│   ├── TvCert.kt                  The TV's own key and certificate (unit tested)
│   ├── PhoneAuth.kt               Pairing code, paired phones, tokens (no Android code, unit tested)
│   ├── HttpGuard.kt               Limits on requests and idle connections (unit tested)
│   ├── WebUrl.kt                  Which addresses the browser may load (unit tested)
│   ├── OrbitAccessibilityService.kt  Back/Home/Recents, focus movement, OK, typing
│   ├── Sources.kt, InputScanner.kt   Inputs, USB drives, signal check
│   ├── ClockDream.kt              "Orbit clock" screensaver
│   └── BootReceiver.kt            Starts the remote at boot; brings Orbit in front of Live TV
└── res/                           Layouts, colours, theme, icons, accessibility + FileProvider config
```

Design choices for a 1 GB, 32-bit TV:
- Plain Android Views + RecyclerView. No Compose, no AppCompat.
- The browser has its own process and closes when left, so the home screen and remote never carry its memory.
- `targetSdk 28` for simple file access on Android 9.
- Uploads and downloads stream straight between disk and network (no buffering in RAM).

### Remote API

All endpoints except `/`, `/api/ping`, `/api/pair` and `/api/app` need a paired phone's token in the header `X-Key`. Responses are JSON (`{"ok":true,...}` or `{"ok":false,"error":"..."}`) unless noted. The same calls work on `http://<TV>:8080` and `https://<TV>:8443`; a token that was used on 8443 once is refused on 8080.

| Method | Path | Parameters / body | Does |
|---|---|---|---|
| GET | `/` | | The remote page |
| GET | `/api/ping` | `n` (random hex digits, 16–64) and `i` (the phone's ids), both optional | Health check; also the encrypted port `tls` and the certificate's SHA-256 `cert`; for a paired phone also `vouch`, the proof that this is its TV and its certificate (`proof`: for older apps) |
| POST | `/api/cast` | | Screen sharing: after the reply the connection carries packets, see [Cast.kt](../orbit/app/src/main/java/dev/orbit/launcher/Cast.kt). Port 8443 only |
| POST | `/api/pair` | JSON body: `code`, `name` | Pairs while the code shows on the TV; returns the phone's `token` and `id` |
| GET | `/api/app` | | The phone app (APK) |
| POST | `/api/unpair` | | Unpairs the phone that asks |
| POST | `/api/handoff` | | A one-time `ticket` (2 minutes) that pairs the phone app from the browser page |
| POST | `/api/ticket` | `path` | A `ticket` (10 minutes) to download that one file |
| GET | `/api/info` | | `model`, `accessibility`, `browser` (on screen), `agent` state, `memory`, `screenW/H` |
| GET | `/api/apps` | | `favourites` and `apps` (`label`, `pkg`) |
| GET | `/api/icon` | `pkg` | App icon, 96×96 PNG |
| POST | `/api/launch` | `pkg` | Open an app (`dev.orbit.launcher.browser` / `.files` = Orbit's own) |
| GET | `/api/sources` | | Inputs and USB drives |
| POST | `/api/source` | `id` | Switch input / open USB drive |
| POST | `/api/key` | `key` = `up` `down` `left` `right` `ok` `back` `home` `recents` `menu` `volup` `voldown` `mute` `playpause` `next` `prev` `rewind` `forward` `settings` `backspace` `enter` | Press a key (Browser on screen → browser; Agent → real key; else accessibility) |
| POST | `/api/text` | body = text, `mode=append`, `enter=1` | Type into the focused text box |
| POST | `/api/url` | body = link or search words | Open in Orbit Browser (or the matching app, per setting) |
| POST | `/api/browser` | `cmd` = `open` (`url`), `move` (`dx`,`dy` in dp), `click`, `scroll` (`dy`), `forward`, `reload`, `start`, `close`, `focusurl` (select the address bar) | Orbit Browser control |
| POST | `/api/upload` | `name`, `dir` (optional), `open=1` (optional), body = file bytes | Save to `dir` or `Download/Orbit/` |
| GET | `/api/files` | `path` (empty = places) | Folder listing |
| GET | `/api/file` | `path`, or `t` = ticket | Download a file (streamed) |
| GET | `/api/thumb` | `path` | JPEG preview of a photo/video |
| POST | `/api/delete` | `path` | Delete a file or folder |
| POST | `/api/openfile` | `path` | Open a file on the TV |
| POST | `/api/play` | `index`, `loop` (off/all/one), `shuffle=1`; body: one path per line | Play videos/songs as a playlist on the TV |
| GET/POST | `/api/player` | POST: `cmd` = toggle / next / prev / stop / loop (`value`) / seek (`value` ms) | Player status (title, index, position, repeat) or control |
| GET | `/api/running` | | Running apps with MB (Agent) and `memory` |
| POST | `/api/close` | `pkg` | Close an app (Agent) |
| POST | `/api/clearram` | | Clear RAM; returns `freedMb`, `closed` |
| GET | `/api/storage` | | Volumes, Received size, biggest apps (Agent) |
| GET | `/api/screen` | `w` (width), `q` (JPEG quality) | Screenshot JPEG (Agent) |
| POST | `/api/tap` | `x`,`y` (+ `x2`,`y2`,`ms` = swipe), TV pixels | Tap/swipe (Agent) |
| GET/POST | `/api/agent` | POST = connect | Agent state |

Example from the PC:

This uses the unencrypted port, so **Remote in web browsers** must be on.

```powershell
$tv = "http://192.168.1.50:8080"
# Once, while the code shows on the TV (Orbit home > Phone). Keep the token private.
$token = (Invoke-RestMethod "$tv/api/pair" -Method Post -ContentType "application/json" -Body '{"code":"<code>","name":"My PC"}').token
$h = @{ "X-Key" = $token }
Invoke-RestMethod "$tv/api/key?key=volup" -Method Post -Headers $h
Invoke-RestMethod "$tv/api/url" -Method Post -Headers $h -Body "youtube.com/tv"
Invoke-RestMethod "$tv/api/upload?name=photo.jpg&open=1" -Method Post -Headers $h -InFile .\photo.jpg
Invoke-RestMethod "$tv/api/clearram" -Method Post -Headers $h
```

## Updating

Both apps look for a new [release](https://github.com/Mysterious-Owl/orbit-tv/releases) on GitHub, at most once a day, when you open the screen below. Nothing is installed until you choose it and confirm Android's own question.

1. **TV first:** Orbit Settings → **App update**.
2. **Then the phone:** in Orbit Remote, tap the TV's name at the top right → **App update**.

A newer phone app can need the newer Orbit on the TV, and then says so. Paired phones stay paired. To install by hand, use the two APKs from the release, or `.\tv.ps1 orbit-install` for the TV.

## Building and installing

Requirements: Android SDK (platform 35, build-tools 36) and Android Studio's bundled Java (JDK 25). Gradle 9.9.4 comes with the wrapper; AGP 9.5.3 has Kotlin built in. Libraries: RecyclerView, AndroidX Core, AndroidX WebKit, ZXing core.

```powershell
.\tv.ps1 orbit-build      # -> orbit\app\build\outputs\apk\release\app-release.apk
.\tv.ps1 orbit-install    # install + permissions + accessibility + set as home + screensaver
```

The release build is minified with R8 and signed with the local debug key, so updates must come from this PC (keep `%USERPROFILE%\.android\debug.keystore` safe).

If `adb install` drops the connection (the TV's Wi-Fi is busy while it streams video), push the APK first:

```powershell
adb push orbit\app\build\outputs\apk\release\app-release.apk /data/local/tmp/orbit.apk
adb shell pm install -r /data/local/tmp/orbit.apk
```

### Gotchas found while building

- Android 9 needs gradient angles in drawables to be a multiple of 45°, or the app crashes at start.
- Google's home screen has system priority 2, so `set-home-activity` alone does nothing. It has to be disabled.
- Phone apps that force portrait can leave `user_rotation=3` / `accelerometer_rotation=1`. Fix with `.\tv.ps1 landscape`.
- Never call Amlogic's `TvControlManager.getInstance()` or `SystemControlManager.getInstance()` from an app: SELinux blocks the services and the calls retry forever (ANR).
- WebView in a second process needs `WebView.setDataDirectorySuffix()` before the first WebView is created.
- `Handler.hasCallbacks()` is Android 10+; it can't be used on this TV.
- YouTube serves its TV layout only to TV browsers: Orbit Browser uses a Smart-TV user agent for `youtube.com/tv` only.

## Browser on 1 GB RAM

Measured on this TV (MemTotal 990 MB):

| Browser | Result |
|---|---|
| Firefox 162 | 5 processes, ~400 MB. **TV restarted** when opening a link |
| Fennec 162 with a trimmed config (1 tab process, no GPU process, small caches, checked in `about:config`) | ~540 MB before any page. **TV restarted** on `m.youtube.com`: free memory 229 → 38 MB in 8 s |
| **Orbit Browser** (WebView) | Start page 160 MB. YouTube TV layout playing video: browser ~245 MB, **~310 MB still free**. `m.youtube.com` playing: ~250 MB, ~380 MB free. No restarts |

Firefox-family browsers (Gecko engine) need more memory than this TV has, whatever the settings. Fennec was uninstalled; its config is kept in `fennec/` for reference.

## Ideas for later

- Faster screen view (hardware video encoding) if 1 fps isn't enough.
- Weather widget, folders, wallpaper choice, "now playing" on the remote page.
