# Troubleshooting

## The PC can't connect to the TV

```
TV not connected (...). Is it on, on Wi-Fi, with USB debugging on?
```

1. TV on (not standby), same network as the PC.
2. Check the TV's IP: Settings → Network & Internet → your Wi-Fi. If it changed, pass it: `.\tv.ps1 info -Ip 192.168.1.x`. Or save it in `tv-ip.txt`. A fixed IP (DHCP reservation) in your router avoids this.
3. A popup on the TV saying "Allow USB debugging?" → tick *Always allow* → OK.
4. Shows `unauthorized`: revoke authorisations in Developer options, reconnect, accept the popup.
5. Still nothing: restart the ADB server with `& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" kill-server`, then try again.

## The phone remote page doesn't load

- Phone on the **same Wi-Fi** as the TV (not mobile data, not a guest network).
- Orbit Settings → Phone remote = **On**.
- In a browser: Orbit Settings → **Remote in web browsers** = **On**. When it is off, only the Orbit Remote app works.
- The TV IP changed: press **Phone** on the Orbit home screen and scan the new code. The phone app finds the TV by itself.
- Check from the PC: `Invoke-WebRequest http://192.168.1.50:8080/api/ping` should return `{"ok":true,...}`.

## The phone has to pair again / the code is refused

- The code is on the TV under Orbit home → **Phone**, and works only while that screen is open. It is new every time. Scanning the QR code fills it in automatically.
- **"Too many wrong codes"**: press Back on the TV and open **Phone** again. Phones that are already paired keep working.
- **"Update the Orbit Remote app"**: the phone app is too old for the Orbit on the TV. Tap **Get the new app** and install it over the old one. Pair again only if it asks for a code.

## Orbit Remote refuses to connect

- **"Orbit on … is too old for this app"**: the phone was updated before the TV. Update Orbit on the TV, then open the app again ([how to update](orbit.md#updating)).
- **"… did not prove who it is"**: what answered is not the TV you paired with, or Orbit was reinstalled or its data was cleared. Open Orbit Remote and, if this is your TV, pair again at home. If you changed nothing on the TV, first check that the phone is on your own Wi-Fi.

## Sharing the phone's screen

- **Nothing is shared:** choose **Share entire screen** when Android asks.
- **Black picture:** protected video (Netflix-type) and some banking apps don't allow it.
- **No sound:** tick **Sound** before you tap **Share**. It needs Android 10 or newer, and some apps don't let their sound be shared.
- **Blurry, or it freezes for a moment:** the Wi-Fi is slow. Put the phone on the 5 GHz network and, if possible, the TV on a network cable.

## Arrows / Back / typing from the phone don't work

- Phone page shows "Arrows, OK, Back and typing need ... Accessibility": turn on TV Settings → Device Preferences → Accessibility → **Orbit phone remote**. Or run `.\tv.ps1 orbit-install` again.
- Arrows do nothing in YouTube / video players / games: expected, see the limits in [orbit.md](orbit.md#limits). Use the Google TV remote in the Google app.
- Typing says "No text box is selected": select the search/text box on the TV first.

## The TV screen is sideways

An app forced portrait mode. Run:

```powershell
.\tv.ps1 landscape
```

## The Home button opens the wrong home screen

```powershell
.\tv.ps1 orbit-home       # make Orbit home
.\tv.ps1 google-home      # or go back to Google's
```

## Orbit crashed or disappeared and there's no home screen

The TV falls back to a basic settings home. From the PC:

```powershell
.\tv.ps1 orbit-install    # reinstall Orbit
# or
.\tv.ps1 google-home      # bring Google's home back
```

To see why it crashed: `& $adb -s 192.168.1.50:5555 logcat -d -b crash`.

## The TV restarts by itself while browsing

Firefox and Fennec (Gecko engine) used up the 1 GB of RAM. Android then killed system processes, the system froze, and the hardware watchdog restarted the TV (20 Dec 2026, Wikipedia in Firefox and YouTube in Fennec). Both were removed.

- Use **Orbit Browser**. It uses much less memory, and it stops the page itself if free memory drops below 75 MB ("Page stopped" message).
- If "Page stopped" appears often: use the YouTube TV layout (start page), and press **Clear RAM** in the remote's System tab first.
- Don't install other Firefox-based browsers on this TV.

## "Allow USB debugging?" popup with key `orbit@tv`

That's the **Orbit Agent** asking for access to the TV's own ADB (see [orbit.md](orbit.md#orbit-agent)). Tick **Always allow from this computer** and press **OK**. It's needed only once.

**Only accept it right after installing Orbit, after tapping Connect, or when connecting your own PC.** If it shows up at any other moment, choose **Cancel**: another device on the Wi-Fi may be asking, and accepting gives it full control of the TV.

If the remote says "Full control is off":
- Wireless ADB is off. Turn on Developer options → USB debugging (and network debugging if shown), or from the PC: `adb tcpip 5555`.
- Then Orbit Settings → Phone remote → Full control, or the remote's System tab → Connect.

## Phone remote: arrows don't work in the YouTube app

Without the Agent, arrows use accessibility, which can't move around apps that draw their own screen. Connect the Agent (above); then the remote sends real key presses.

## The TV drops off Wi-Fi for a minute

Seen 4 times on 20 Dec (`adb` says "device offline", the remote says "TV not reachable"). The TV's log shows the **router** disconnecting it (`wpa_supplicant: CTRL-EVENT-DISCONNECTED ... reason=0`); it reconnects within seconds but is unreachable for 1–2 minutes. It comes back by itself. Things to try on the router: restart it / update firmware, give the TV a fixed address (DHCP reservation for MAC `0c:9a:42:63:47:07`), turn off band steering / "smart connect". For installs, push the APK first (see [orbit.md](orbit.md#building-and-installing)). If it happens often, use the 5 GHz network if the TV supports it, or move the router closer.

## The TV feels slow

- `.\tv.ps1 ram` shows what's using memory.
- Press **Clear RAM** in the remote's System tab (closes background apps).
- Developer options → Background process limit → "At most 2 processes" (resets on restart).
- Restart the TV once in a while (`& $adb -s 192.168.1.50:5555 reboot`).

## Something is missing after the cleanup

| Missing | Fix |
|---|---|
| Netflix / Prime Video | `.\tv.ps1 reinstall com.netflix.ninja` / `com.amazon.amazonvideo.livingroom` (factory version; may be too old to work: install a current APK with `.\tv.ps1 install`) |
| Any removed built-in app | `.\tv.ps1 reinstall <package>`; see [tv-changes.md](tv-changes.md) |
| All removed built-in apps | `.\tv.ps1 restore-removed` |
| PatchWall / Google home / Xiaomi updates | `.\tv.ps1 restore` |
| JioHotstar, SonyLIV, JioCinema, MX Player | Reinstall from the Play Store |

## Starting completely fresh

A factory reset undoes everything: Settings → Device Preferences → About → Reset. To redo the setup afterwards:

1. Turn on Developer options + USB debugging again, and accept the ADB popup.
2. `.\tv.ps1 orbit-install`
3. Accept the Orbit Agent popup. Then pair the phones again (Orbit home → Phone); the phone app comes with Orbit (System tab → Get the app)
4. Remove apps again: for each line in `removed-apps.txt`, run `.\tv.ps1 uninstall <package>`. Then disable the ones in [tv-changes.md §2](tv-changes.md#2-disabled-apps-still-installed-switched-off).
