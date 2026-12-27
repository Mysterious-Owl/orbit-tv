package dev.orbit.launcher

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * TV-wide actions for the phone/laptop remote. Most need the [Agent]; without
 * it they fall back to what a normal app can see.
 */
object TvSystem {

    /** Never closed by Clear RAM / Close app: the system, Orbit itself, keyboard, voice search. */
    private val PROTECTED = setOf(
        "android", "system", "com.android.systemui", "com.android.phone", "com.android.providers.media",
        "com.google.android.gms", "com.google.android.gsf", "com.google.android.katniss",
        "com.google.android.webview", "com.android.bluetooth", "com.android.se", "com.android.nfc",
        "com.google.android.inputmethod.latin", "com.google.android.leanback.ime",
    )

    fun memInfo(): JSONObject {
        val o = JSONObject()
        try {
            File("/proc/meminfo").forEachLine { line ->
                val k = line.substringBefore(':')
                if (k == "MemTotal" || k == "MemAvailable") {
                    o.put(if (k == "MemTotal") "totalMb" else "availableMb",
                        line.filter { it.isDigit() }.toLong() / 1024)
                }
            }
        } catch (_: Exception) {}
        return o
    }

    private fun protectedPkgs(ctx: Context): Set<String> {
        val ime = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore('/')
        return PROTECTED + ctx.packageName + listOfNotNull(ime)
    }

    /** Package of the app on screen, via the agent. */
    fun foreground(ctx: Context): String? {
        val out = Agent.shell(ctx, "dumpsys activity activities | grep -m1 mResumedActivity") ?: return null
        return Regex("""u0 ([\w.]+)/""").find(out)?.groupValues?.get(1)
    }

    /** Running apps with memory use, biggest first. Needs the agent. */
    fun runningApps(ctx: Context): JSONObject {
        val ps = Agent.shell(ctx, "ps -A -o USER,RSS,NAME")
            ?: return JSONObject().put("ok", false).put("error", agentError())
        val fg = foreground(ctx)
        val prot = protectedPkgs(ctx)
        val pm = ctx.packageManager
        val rss = LinkedHashMap<String, Long>()
        val procs = HashMap<String, Int>()
        for (line in ps.lines().drop(1)) {
            val p = line.trim().split(Regex("\\s+"))
            if (p.size < 3) continue
            val name = p[2]
            val pkg = name.substringBefore(':')
            if (!pkg.contains('.')) continue
            // Only real app packages (skip native daemons with dots in their names).
            if (!(p[0].startsWith("u0_a") || p[0] == "system" || p[0] == "radio" || p[0] == "bluetooth" || p[0] == "nfc")) continue
            val kb = p[1].toLongOrNull() ?: continue
            rss[pkg] = (rss[pkg] ?: 0) + kb
            procs[pkg] = (procs[pkg] ?: 0) + 1
        }
        val arr = JSONArray()
        for ((pkg, kb) in rss.entries.sortedByDescending { it.value }) {
            val ai = try { pm.getApplicationInfo(pkg, 0) } catch (_: PackageManager.NameNotFoundException) { null }
                ?: continue
            arr.put(JSONObject()
                .put("pkg", pkg)
                .put("label", if (pkg == ctx.packageName) "Orbit" else ai.loadLabel(pm).toString())
                .put("mb", kb / 1024)
                .put("processes", procs[pkg])
                .put("system", (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0)
                .put("foreground", pkg == fg)
                .put("canClose", canClose(pkg, prot)))
        }
        return JSONObject().put("ok", true).put("apps", arr).put("memory", memInfo())
    }

    /** System parts that must keep running: TV inputs (Amlogic/DroidLogic), content providers, protected list. */
    private fun canClose(pkg: String, prot: Set<String>) =
        pkg !in prot && !pkg.startsWith("com.android.providers") && !pkg.startsWith("com.droidlogic")

    fun closeApp(ctx: Context, pkg: String): JSONObject {
        if (!Regex("[\\w.]+").matches(pkg)) return err("Bad package name")
        if (!canClose(pkg, protectedPkgs(ctx))) return err("This app is needed by the TV and can't be closed")
        val before = memInfo().optLong("availableMb")
        Agent.shell(ctx, "am force-stop $pkg") ?: return err(agentError())
        Thread.sleep(600)
        return JSONObject().put("ok", true).put("freedMb", memInfo().optLong("availableMb") - before)
    }

    /**
     * Clear RAM: closes every app you can open from the app list (except the one on
     * screen and protected ones), then asks Android to drop all cached background apps.
     */
    fun clearRam(ctx: Context): JSONObject {
        val before = memInfo().optLong("availableMb")
        if (!Agent.connected && Agent.shell(ctx, "true") == null) {
            // Without the agent: only what Android lets an app do.
            val am = ctx.getSystemService(android.app.ActivityManager::class.java)
            for (a in Apps.load(ctx, icons = false)) am.killBackgroundProcesses(a.owner)
            Thread.sleep(800)
            return JSONObject().put("ok", true).put("closed", JSONArray())
                .put("freedMb", memInfo().optLong("availableMb") - before)
                .put("note", "Basic mode: " + agentError())
        }
        val fg = foreground(ctx)
        val prot = protectedPkgs(ctx)
        val userFacing = Apps.load(ctx, icons = false).map { it.owner }.toSet()
        val ps = Agent.shell(ctx, "ps -A -o NAME") ?: ""
        val running = ps.lines().map { it.trim().substringBefore(':') }.toSet()
        val closed = JSONArray()
        val cmds = StringBuilder()
        for (pkg in userFacing) {
            if (pkg in running && pkg != fg && canClose(pkg, prot)) {
                cmds.append("am force-stop ").append(pkg).append("; ")
                closed.put(pkg)
            }
        }
        cmds.append("am kill-all")
        Agent.shell(ctx, cmds.toString(), 30_000)
        Thread.sleep(1000)
        return JSONObject().put("ok", true).put("closed", closed)
            .put("freedMb", memInfo().optLong("availableMb") - before)
    }

    /** Free/used space plus the biggest apps (app sizes need the agent). */
    fun storage(ctx: Context): JSONObject {
        val o = JSONObject().put("ok", true)
        val vols = JSONArray()
        fun vol(label: String, path: File) {
            try {
                val s = StatFs(path.path)
                vols.put(JSONObject().put("label", label).put("path", path.path)
                    .put("totalMb", s.totalBytes / 1048576).put("freeMb", s.availableBytes / 1048576))
            } catch (_: Exception) {}
        }
        vol("Internal storage", Environment.getDataDirectory())
        for (u in Files.usbRoots()) vol("USB: ${u.name}", u)
        o.put("volumes", vols)

        val received = Files.receivedDir()
        o.put("receivedMb", (received.walkTopDown().filter { it.isFile }.sumOf { it.length() }) / 1048576)

        val ds = Agent.shell(ctx, "dumpsys diskstats", 20_000)
        if (ds != null) {
            fun list(key: String): List<String> =
                Regex("$key: \\[(.*?)]").find(ds)?.groupValues?.get(1)?.split(",")?.map { it.trim().trim('"') } ?: emptyList()
            val names = list("Package Names")
            val app = list("App Sizes").map { it.toLongOrNull() ?: 0 }
            val data = list("App Data Sizes").map { it.toLongOrNull() ?: 0 }
            val cache = list("Cache Sizes").map { it.toLongOrNull() ?: 0 }
            val pm = ctx.packageManager
            val apps = names.indices.map { i ->
                Triple(names[i], (app.getOrElse(i) { 0 } + data.getOrElse(i) { 0 }), cache.getOrElse(i) { 0 })
            }.sortedByDescending { it.second }.take(25)
            val arr = JSONArray()
            for ((pkg, total, c) in apps) {
                val label = try { pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString() } catch (_: Exception) { pkg }
                arr.put(JSONObject().put("pkg", pkg).put("label", label)
                    .put("mb", total / 1048576).put("cacheMb", c / 1048576))
            }
            o.put("apps", arr)
        } else {
            o.put("appsNote", agentError())
        }
        return o
    }

    /** Screenshot as JPEG, scaled to [width] px. Needs the agent. Protected video shows black. */
    fun screenshot(ctx: Context, width: Int, quality: Int): ByteArray? {
        val raw = Agent.shellBytes(ctx, "screencap", 10_000) ?: return null
        if (raw.size < 16) return null
        val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val w = b.int; val h = b.int; val format = b.int
        if (w <= 0 || h <= 0 || w > 8192 || h > 8192) return null
        // 1/2 = RGBA/RGBX_8888, 5 = BGRA_8888, 4 = RGB_565
        val bpp = if (format == 4) 2 else 4
        val pixels = w.toLong() * h * bpp
        val header = raw.size - pixels       // 12 bytes on Android 9, 16 on newer
        if (header < 12 || header > 64) return null

        // Convert and scale in plain Kotlin (nearest pixel). Bitmap.copyPixelsFromBuffer
        // crashed natively (SIGSEGV) on this TV, taking the whole Orbit process down.
        val outW = width.coerceIn(160, w)
        val outH = (h.toLong() * outW / w).toInt().coerceAtLeast(1)
        val out = IntArray(outW * outH)
        val base = header.toInt()
        for (oy in 0 until outH) {
            val sy = (oy.toLong() * h / outH).toInt()
            val row = base + sy * w * bpp
            for (ox in 0 until outW) {
                val i = row + (ox.toLong() * w / outW).toInt() * bpp
                out[oy * outW + ox] = if (bpp == 2) {
                    val v = (raw[i].toInt() and 0xff) or ((raw[i + 1].toInt() and 0xff) shl 8)
                    val r = (v shr 11 and 31) shl 3; val g = (v shr 5 and 63) shl 2; val bl = (v and 31) shl 3
                    (0xff shl 24) or (r shl 16) or (g shl 8) or bl
                } else {
                    val c0 = raw[i].toInt() and 0xff; val c1 = raw[i + 1].toInt() and 0xff; val c2 = raw[i + 2].toInt() and 0xff
                    if (format == 5) (0xff shl 24) or (c2 shl 16) or (c1 shl 8) or c0
                    else (0xff shl 24) or (c0 shl 16) or (c1 shl 8) or c2
                }
            }
        }
        val bmp = Bitmap.createBitmap(out, outW, outH, Bitmap.Config.ARGB_8888)
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(30, 90), bos)
        bmp.recycle()
        return bos.toByteArray()
    }

    fun screenSize(ctx: Context): Pair<Int, Int> {
        val m = android.util.DisplayMetrics()
        ctx.getSystemService(android.view.WindowManager::class.java).defaultDisplay.getRealMetrics(m)
        return m.widthPixels to m.heightPixels
    }

    // ------------------------------------------------------------------ input via agent

    private val KEYCODES = mapOf(
        "up" to 19, "down" to 20, "left" to 21, "right" to 22, "ok" to 23, "back" to 4, "home" to 3,
        "recents" to 187, "menu" to 82, "playpause" to 85, "next" to 87, "prev" to 88, "rewind" to 89,
        "forward" to 90, "settings" to 176, "power" to 26, "search" to 84,
        "backspace" to 67, "enter" to 66, "tab" to 61, "escape" to 111,
    )

    /**
     * Linux key codes the TV's own remote receiver ("aml_keypad", /dev/input/event0) sends, from its key layout
     * (/vendor/usr/keylayout/Vendor_0001_Product_0001.kl). Writing these straight into that device takes a few
     * ms; `input keyevent` starts a Java program each time (1.4-1.9 s measured on this TV).
     */
    private val LINUX_KEYS = mapOf(
        "up" to 103, "down" to 108, "left" to 105, "right" to 106, "ok" to 232, "back" to 158, "home" to 102,
        "menu" to 139, "playpause" to 119, "next" to 123, "prev" to 122, "rewind" to 121, "forward" to 120,
    )
    private const val KEYPAD = "/dev/input/event0"

    fun hasKey(k: String) = k in KEYCODES

    fun key(ctx: Context, k: String): Boolean {
        val code = KEYCODES[k] ?: return false
        LINUX_KEYS[k]?.let { lk ->
            if (Agent.pipe(ctx, "head -c 64 > $KEYPAD && echo ok", keyEvents(lk))?.contains("ok") == true) return true
        }
        return Agent.shell(ctx, "input keyevent $code", 5000) != null
    }

    /** Key down, sync, key up, sync: four 16-byte input_event structs (32-bit ARM; time is filled in by the kernel). */
    private fun keyEvents(code: Int): ByteArray {
        val b = java.nio.ByteBuffer.allocate(64).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        fun ev(type: Int, c: Int, v: Int) { b.putInt(0).putInt(0).putShort(type.toShort()).putShort(c.toShort()).putInt(v) }
        ev(1, code, 1); ev(0, 0, 0); ev(1, code, 0); ev(0, 0, 0)
        return b.array()
    }

    fun tap(ctx: Context, x: Int, y: Int): Boolean =
        Agent.shell(ctx, "input tap $x $y", 5000) != null

    fun swipe(ctx: Context, x1: Int, y1: Int, x2: Int, y2: Int, ms: Int): Boolean =
        Agent.shell(ctx, "input swipe $x1 $y1 $x2 $y2 ${ms.coerceIn(50, 3000)}", 8000) != null

    fun agentError(): String = when (Agent.state) {
        "waiting" -> "Allow \"USB debugging\" on the TV screen (tick Always allow), then try again"
        "off" -> "Full control is off: wireless ADB is not on (TV Settings > Device Preferences > Developer options)"
        else -> "Full control is not connected" + (Agent.lastError?.let { ": $it" } ?: "")
    }

    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg)
}
