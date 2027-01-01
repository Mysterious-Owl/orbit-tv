<#
  tv.ps1 - helper for the Mi TV (MiTV_AXSO0, Android 9) over Wi-Fi ADB.

  Usage (from PowerShell in this folder):
    .\tv.ps1 connect              Connect to the TV
    .\tv.ps1 info                 Model, Android version, RAM, storage summary
    .\tv.ps1 ram                  RAM use per process      -> reports\ram-*.csv
    .\tv.ps1 storage              Storage use per app      -> reports\storage-*.csv
    .\tv.ps1 report               Both ram + storage
    .\tv.ps1 apps                 List installed apps (user / system / disabled) -> reports\apps-*.csv
    .\tv.ps1 install <file.apk>   Install an APK (use armeabi-v7a / arm32 builds)
    .\tv.ps1 disable <package>    Turn an app off (reversible)
    .\tv.ps1 enable  <package>    Turn an app back on
    .\tv.ps1 uninstall <package>  Remove an app (built-in apps: removed for user, can be restored)
    .\tv.ps1 reinstall <package>  Bring back a built-in app removed with 'uninstall'
    .\tv.ps1 restore              Re-enable everything we disabled (PatchWall, Mi TV+, updater, Google home, galleries)
    .\tv.ps1 orbit-build          Build the Orbit home screen app (orbit\ folder)
    .\tv.ps1 orbit-install        Install Orbit, grant permissions, make it the home screen
    .\tv.ps1 google-home          Switch back to Google's home screen
    .\tv.ps1 orbit-home           Switch to Orbit as home again
    .\tv.ps1 landscape            Fix a sideways (portrait) screen
    .\tv.ps1 restore-removed      Bring back every built-in app listed in removed-apps.txt
    .\tv.ps1 boottime             How long the last startup took (run soon after a restart)
    .\tv.ps1 shell                Open an ADB shell on the TV

  Set a different IP with:  .\tv.ps1 info -Ip 192.168.1.50
  or save it once in tv-ip.txt next to this script.
#>
param(
    [Parameter(Position = 0)][string]$Command = "info",
    [Parameter(Position = 1)][string]$Arg,
    [string]$Ip
)

$ErrorActionPreference = "Stop"
# The TV address: -Ip, else the first line of tv-ip.txt (not in git), else a placeholder.
$IpFile = Join-Path $PSScriptRoot "tv-ip.txt"
if (-not $Ip -and (Test-Path $IpFile)) { $Ip = "$(Get-Content $IpFile -TotalCount 1)".Trim() }
if (-not $Ip) { $Ip = "192.168.1.50" }
$Target = "${Ip}:5555"
$Adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $Adb)) {
    $found = Get-Command adb -ErrorAction SilentlyContinue
    if ($found) { $Adb = $found.Source } else { throw "adb.exe not found. Install Android platform-tools." }
}
$ReportDir = Join-Path $PSScriptRoot "reports"
$Stamp = Get-Date -Format "yyyy-MM-dd_HHmm"

# Apps this setup turned off. 'restore' turns them back on.
$DisabledByUs = @(
    "com.mitv.tvhome.atv",            # PatchWall
    "com.mitv.tvhome.mitvplus",       # Mi TV+
    "com.xiaomi.mitv.updateservice",  # Xiaomi firmware updater
    "com.google.android.tvlauncher",  # Google TV home (replaced by Orbit)
    "com.mitv.gallery",               # Xiaomi Gallery (replaced by Orbit Files)
    "com.android.gallery3d"           # Android Gallery (replaced by Orbit Files)
)
$OrbitPkg = "dev.orbit.launcher"
$OrbitApk = Join-Path $PSScriptRoot "orbit\app\build\outputs\apk\release\app-release.apk"

function Invoke-Tv {
    # Plain function using $args on purpose: an advanced function would treat
    # adb flags like "-d" as PowerShell's own -Debug switch.
    & $Adb -s $Target @args
}

function Connect-Tv {
    $state = (& $Adb -s $Target get-state 2>$null)
    if ($state -ne "device") {
        & $Adb connect $Target | Out-Host
        Start-Sleep 2
        $state = (& $Adb -s $Target get-state 2>$null)
        if ($state -ne "device") {
            throw "TV not connected ($state). Is it on, on Wi-Fi, with USB debugging on? Accept the popup on the TV if shown."
        }
    }
}

function Save-Csv($rows, $name) {
    New-Item -ItemType Directory -Force $ReportDir | Out-Null
    $path = Join-Path $ReportDir "$name-$Stamp.csv"
    $rows | Export-Csv -Path $path -NoTypeInformation -Encoding UTF8
    Write-Host "Saved: $path" -ForegroundColor Green
}

function MB($bytes) { [math]::Round([double]$bytes / 1MB, 1) }

function Get-AppSets {
    $user     = Invoke-Tv shell pm list packages -3 | ForEach-Object { $_ -replace '^package:', '' }
    $disabled = Invoke-Tv shell pm list packages -d | ForEach-Object { $_ -replace '^package:', '' }
    @{ User = @($user); Disabled = @($disabled) }
}

function Get-RamReport {
    # Overall memory
    $mi = @{}
    Invoke-Tv shell cat /proc/meminfo | ForEach-Object {
        if ($_ -match '^(\w+):\s+(\d+) kB') { $mi[$Matches[1]] = [int64]$Matches[2] }
    }
    $summary = foreach ($k in "MemTotal", "MemAvailable", "MemFree", "Cached", "Buffers", "SwapTotal", "SwapFree") {
        if ($mi.ContainsKey($k)) { [pscustomobject]@{ Metric = $k; MB = [math]::Round($mi[$k] / 1024, 1) } }
    }
    $used = $mi["MemTotal"] - $mi["MemAvailable"]
    $summary += [pscustomobject]@{ Metric = "UsedApprox (Total-Available)"; MB = [math]::Round($used / 1024, 1) }

    # Per process (PSS = real share of RAM each process uses)
    $sets = Get-AppSets
    $inSection = $false
    $procs = foreach ($line in (Invoke-Tv shell dumpsys meminfo)) {
        if ($line -match '^Total PSS by process') { $inSection = $true; continue }
        if ($inSection -and $line.Trim() -eq "") { break }
        if ($inSection -and $line -match '^\s*([\d,]+)K: (\S+) \(pid (\d+)(?: / ([^)]+))?\)') {
            $name = $Matches[2]
            $pkg = ($name -split ':')[0]
            [pscustomobject]@{
                Process   = $name
                PID       = [int]$Matches[3]
                RAM_MB    = [math]::Round([double]($Matches[1] -replace ',', '') / 1024, 1)
                Pct_of_Total = [math]::Round(([double]($Matches[1] -replace ',', '')) / $mi["MemTotal"] * 100, 1)
                Type      = if ($sets.User -contains $pkg) { "user app" } elseif ($pkg -match '\.') { "system app" } else { "system process" }
                State     = if ($Matches[4]) { $Matches[4] } else { "" }
            }
        }
    }
    $procs = $procs | Sort-Object RAM_MB -Descending

    Write-Host "`n== RAM summary ==" -ForegroundColor Cyan
    $summary | Format-Table -AutoSize | Out-Host
    Write-Host "== Top 20 processes by RAM ==" -ForegroundColor Cyan
    $procs | Select-Object -First 20 | Format-Table -AutoSize | Out-Host

    Save-Csv $summary "ram-summary"
    Save-Csv $procs "ram-processes"
}

function Get-StorageReport {
    # Partitions
    $parts = Invoke-Tv shell df -k | Select-Object -Skip 1 | ForEach-Object {
        $f = $_ -split '\s+'
        if ($f.Count -ge 6 -and $f[5] -match '^/(|data|system|vendor|product|odm|cache|storage/emulated)$') {
            [pscustomobject]@{
                Mount   = $f[5]
                Size_MB = [math]::Round([double]$f[1] / 1024, 1)
                Used_MB = [math]::Round([double]$f[2] / 1024, 1)
                Free_MB = [math]::Round([double]$f[3] / 1024, 1)
                UsePct  = $f[4]
            }
        }
    }

    # Per app (Android's cached disk stats; refreshed by the system roughly daily)
    $ds = @{}
    Invoke-Tv shell dumpsys diskstats | ForEach-Object {
        if ($_ -match '^([A-Za-z ]+): (\[.*\])$') { $ds[$Matches[1]] = $Matches[2] | ConvertFrom-Json }
        elseif ($_ -match '^([A-Za-z ]+ Size): (\d+)$') { $ds[$Matches[1]] = [int64]$Matches[2] }
    }
    $sets = Get-AppSets
    $names = @($ds["Package Names"])
    $apps = for ($i = 0; $i -lt $names.Count; $i++) {
        $a = [int64]$ds["App Sizes"][$i]; $d = [int64]$ds["App Data Sizes"][$i]; $c = [int64]$ds["Cache Sizes"][$i]
        [pscustomobject]@{
            Package  = $names[$i]
            Total_MB = MB ($a + $d + $c)
            App_MB   = MB $a
            Data_MB  = MB $d
            Cache_MB = MB $c
            Type     = if ($sets.User -contains $names[$i]) { "user app" } else { "system app" }
            Disabled = $sets.Disabled -contains $names[$i]
        }
    }
    $apps = $apps | Sort-Object Total_MB -Descending

    $cats = foreach ($k in "App Size", "App Data Size", "App Cache Size", "System Size", "Photos Size", "Videos Size", "Audio Size", "Downloads Size", "Other Size") {
        if ($ds.ContainsKey($k)) { [pscustomobject]@{ Category = $k; MB = MB $ds[$k] } }
    }

    Write-Host "`n== Partitions ==" -ForegroundColor Cyan
    $parts | Format-Table -AutoSize | Out-Host
    Write-Host "== Storage by category ==" -ForegroundColor Cyan
    $cats | Format-Table -AutoSize | Out-Host
    Write-Host "== Top 20 apps by storage ==" -ForegroundColor Cyan
    $apps | Select-Object -First 20 | Format-Table -AutoSize | Out-Host
    Write-Host "Note: per-app sizes are Android's cached stats; newly installed apps may not appear until the TV refreshes them." -ForegroundColor DarkGray

    Save-Csv $parts "storage-partitions"
    Save-Csv $cats "storage-categories"
    Save-Csv $apps "storage-apps"
}

function Get-AppList {
    $sets = Get-AppSets
    $all = Invoke-Tv shell pm list packages | ForEach-Object { $_ -replace '^package:', '' } | Sort-Object
    $rows = foreach ($p in $all) {
        [pscustomobject]@{
            Package  = $p
            Type     = if ($sets.User -contains $p) { "user app" } else { "system app" }
            Disabled = $sets.Disabled -contains $p
        }
    }
    $rows | Format-Table -AutoSize | Out-Host
    Save-Csv $rows "apps"
}

Connect-Tv
switch ($Command.ToLower()) {
    "connect" { Invoke-Tv shell getprop ro.product.model; Write-Host "Connected to $Target" -ForegroundColor Green }
    "info" {
        Invoke-Tv shell "echo Model: `$(getprop ro.product.model); echo Android: `$(getprop ro.build.version.release); echo CPU: `$(getprop ro.product.cpu.abilist); grep -E 'MemTotal|MemAvailable' /proc/meminfo; df -h /data | tail -1"
    }
    "ram"     { Get-RamReport }
    "storage" { Get-StorageReport }
    "report"  { Get-RamReport; Get-StorageReport }
    "apps"    { Get-AppList }
    "install" {
        if (-not $Arg) { throw "Usage: .\tv.ps1 install <file.apk>" }
        Invoke-Tv install -r $Arg
    }
    "disable" {
        if (-not $Arg) { throw "Usage: .\tv.ps1 disable <package>" }
        Invoke-Tv shell pm disable-user --user 0 $Arg
    }
    "enable" {
        if (-not $Arg) { throw "Usage: .\tv.ps1 enable <package>" }
        Invoke-Tv shell pm enable $Arg
    }
    "uninstall" {
        if (-not $Arg) { throw "Usage: .\tv.ps1 uninstall <package>" }
        $sets = Get-AppSets
        if ($sets.User -contains $Arg) {
            # App you installed: removed completely
            Invoke-Tv uninstall $Arg
        } else {
            # Built-in app: removed for this user only; the original stays in /system,
            # so it does not free system space and can come back with 'reinstall'.
            Write-Host "$Arg is a built-in app: removing it for the user only (undo: .\tv.ps1 reinstall $Arg)" -ForegroundColor Yellow
            Invoke-Tv shell pm uninstall -k --user 0 $Arg
        }
    }
    "reinstall" {
        if (-not $Arg) { throw "Usage: .\tv.ps1 reinstall <package>" }
        Invoke-Tv shell cmd package install-existing $Arg
    }
    "restore" { foreach ($p in $DisabledByUs) { Invoke-Tv shell pm enable $p } }
    "orbit-build" {
        $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
        Push-Location (Join-Path $PSScriptRoot "orbit")
        try { .\gradlew.bat assembleRelease --console=plain -q } finally { Pop-Location }
        if ($LASTEXITCODE -ne 0) { throw "Build failed" }
        Write-Host "Built: $OrbitApk" -ForegroundColor Green
    }
    "orbit-install" {
        # Install Orbit, give it its permissions, and make it the home screen.
        if (-not (Test-Path $OrbitApk)) { throw "Build first: .\tv.ps1 orbit-build" }
        Invoke-Tv install -r $OrbitApk
        Invoke-Tv shell pm grant $OrbitPkg android.permission.WRITE_EXTERNAL_STORAGE
        Invoke-Tv shell pm grant $OrbitPkg android.permission.READ_EXTERNAL_STORAGE
        Invoke-Tv shell appops set $OrbitPkg REQUEST_INSTALL_PACKAGES allow
        Invoke-Tv shell settings put secure enabled_accessibility_services "$OrbitPkg/$OrbitPkg.OrbitAccessibilityService"
        Invoke-Tv shell settings put secure accessibility_enabled 1
        Invoke-Tv shell cmd package set-home-activity "$OrbitPkg/.HomeActivity"
        Invoke-Tv shell pm disable-user --user 0 com.google.android.tvlauncher
        # Screensaver: Orbit clock after 15 minutes idle
        Invoke-Tv shell settings put secure screensaver_enabled 1
        Invoke-Tv shell settings put secure screensaver_components "$OrbitPkg/.ClockDream"
        Invoke-Tv shell settings put secure screensaver_default_component "$OrbitPkg/.ClockDream"
        Invoke-Tv shell settings put secure screensaver_activate_on_sleep 1
        Invoke-Tv shell settings put system screen_off_timeout 900000
        Invoke-Tv shell input keyevent KEYCODE_HOME
        Write-Host "Orbit installed and set as home." -ForegroundColor Green
    }
    "google-home" {
        # Go back to Google's home screen (Orbit stays installed).
        Invoke-Tv shell pm enable com.google.android.tvlauncher
        Invoke-Tv shell cmd package set-home-activity com.google.android.tvlauncher/.MainActivity
        Invoke-Tv shell input keyevent KEYCODE_HOME
    }
    "landscape" {
        # Fix a sideways screen left behind by a phone app that forced portrait.
        Invoke-Tv shell settings put system accelerometer_rotation 0
        Invoke-Tv shell settings put system user_rotation 0
    }
    "orbit-home" {
        Invoke-Tv shell cmd package set-home-activity "$OrbitPkg/.HomeActivity"
        Invoke-Tv shell pm disable-user --user 0 com.google.android.tvlauncher
        Invoke-Tv shell input keyevent KEYCODE_HOME
    }
    "restore-removed" {
        # Brings back every built-in app listed in removed-apps.txt
        $list = Join-Path $PSScriptRoot "removed-apps.txt"
        foreach ($p in (Get-Content $list | Where-Object { $_.Trim() })) {
            Write-Host "$p : " -NoNewline; Invoke-Tv shell cmd package install-existing $p.Trim()
        }
    }
    "boottime" {
        # Seconds from power-on until Android reported boot complete (since the last restart)
        $up = Invoke-Tv shell cat /proc/uptime
        Write-Host "Uptime now: $(([double]($up -split ' ')[0]).ToString('0')) s"
        $evt = Invoke-Tv shell "logcat -d -b events | grep boot_progress_enable_screen | tail -1"
        if ($evt -match 'boot_progress_enable_screen: (\d+)') { Write-Host "Screen ready after boot: $([math]::Round([int]$Matches[1]/1000,1)) s" -ForegroundColor Green }
        else { Write-Host "Boot timing not in log anymore (log rotated). Run right after a restart." }
    }
    "shell"   { & $Adb -s $Target shell }
    default   { Get-Help $PSCommandPath; throw "Unknown command: $Command" }
}
