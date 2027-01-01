# tv.ps1 reference

[tv.ps1](../tv.ps1) is a PowerShell helper that talks to the TV over Wi-Fi ADB. It connects automatically on every command.

```powershell
.\tv.ps1 <command> [argument] [-Ip 192.168.1.50]
```

If PowerShell blocks the script, run it once with:
`powershell -ExecutionPolicy Bypass -File .\tv.ps1 <command>`

## Information and reports

| Command | What it does |
|---|---|
| `connect` | Connect to the TV and print its model |
| `info` | Model, Android version, CPU type, RAM, free storage |
| `ram` | RAM summary + RAM per process → `reports\ram-summary-*.csv`, `reports\ram-processes-*.csv` |
| `storage` | Partitions, storage by category, storage per app → `reports\storage-*.csv` |
| `report` | `ram` + `storage` together |
| `apps` | Every installed app, with built-in/user and disabled flags → `reports\apps-*.csv` |
| `boottime` | Seconds from power-on to screen ready (run soon after a restart) |

### CSV columns

| File | Columns |
|---|---|
| `ram-summary` | Metric, MB (MemTotal, MemAvailable, MemFree, Cached, Buffers, Swap, UsedApprox) |
| `ram-processes` | Process, PID, RAM_MB (PSS), Pct_of_Total, Type, State |
| `storage-partitions` | Mount, Size_MB, Used_MB, Free_MB, UsePct |
| `storage-categories` | Category, MB |
| `storage-apps` | Package, Total_MB, App_MB, Data_MB, Cache_MB, Type, Disabled |
| `apps` | Package, Type, Disabled |

Per-app storage comes from Android's own stored figures (`dumpsys diskstats`), which it refreshes about once a day, so newly installed apps may be missing.

## Managing apps

| Command | What it does |
|---|---|
| `install <file.apk>` | Install or update an APK. Use **armeabi-v7a / arm32** builds |
| `uninstall <package>` | Store apps: removed completely. Built-in apps: removed for the user (restorable) |
| `reinstall <package>` | Bring back a built-in app removed with `uninstall` |
| `disable <package>` | Turn an app off (stays installed) |
| `enable <package>` | Turn an app back on |
| `restore` | Re-enable PatchWall, Mi TV+, the Xiaomi updater, Google's home screen and the two Gallery apps |
| `restore-removed` | Bring back every built-in app in `removed-apps.txt` |

## Orbit

| Command | What it does |
|---|---|
| `orbit-build` | Build the Orbit APK from `orbit\` |
| `orbit-install` | Install Orbit, grant its permissions, turn on its accessibility service, make it home |
| `google-home` | Switch back to Google's home screen (Orbit stays installed) |
| `orbit-home` | Make Orbit the home screen again |

## Other

| Command | What it does |
|---|---|
| `landscape` | Fix a sideways screen left behind by a phone app that forced portrait |
| `shell` | Open an interactive ADB shell on the TV |

## Useful raw ADB commands

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb -s 192.168.1.50:5555 shell screencap -p /sdcard/s.png   # screenshot
& $adb -s 192.168.1.50:5555 pull /sdcard/s.png .
& $adb -s 192.168.1.50:5555 shell input keyevent KEYCODE_HOME   # press Home
& $adb -s 192.168.1.50:5555 logcat -d -b crash                  # recent crashes
& $adb -s 192.168.1.50:5555 reboot
```

> Save screenshots with `pull`, not with PowerShell's `>` redirect. PowerShell 5.1 corrupts binary output.
