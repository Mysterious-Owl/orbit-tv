package dev.orbit.launcher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import dev.orbit.shared.Proof
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread

/**
 * The phone remote: the page and everything it can do. Every /api call needs the token the phone got when it
 * paired (header X-Key), see [PhoneAuth]. Open to all: the page itself, ping, pair and the phone app.
 */
class RemoteServer(private val ctx: Context) : HttpServer() {

    private val main = Handler(Looper.getMainLooper())
    private val auth = Phones.auth(ctx)
    private val downloads = Tickets(SystemClock::elapsedRealtime, 10 * 60_000)
    private val iconCache = ConcurrentHashMap<String, ByteArray>()
    private val prefs = Prefs(ctx)
    @Volatile private var cert = ""   // fingerprint, once the encrypted door is open

    fun start() {
        listen(Prefs.PORT, null)
        // Uploads that were cut off by a power cut.
        Files.receivedDir().listFiles { f -> f.name.startsWith(PART) && f.name.endsWith(".part") }?.forEach { it.delete() }
        // Making the key takes a moment the first time.
        thread(name = "orbit-tls", isDaemon = true) {
            try {
                val c = TvCert.load(File(ctx.filesDir, "tls"))
                listen(Prefs.TLS_PORT, c.context())
                cert = c.fingerprint
            } catch (e: Exception) {
                Log.e(TAG, "No encrypted connections", e)
            }
        }
    }

    // ---------------------------------------------------------------- routing

    override fun open(req: Request): Response? = when (req.path) {
        "/", "/index.html" -> page()
        "/api/ping" -> json(ping(req))   // lets the phone app recognise the TV while it searches the network
        "/api/pair" -> pair(req)
        "/api/app" -> phoneApp()
        else -> if (req.path.startsWith("/api/")) null else err(404, "Not found")
    }

    /** The remote page, packed once: a quarter of the size on the Wi-Fi. */
    private val packedPage by lazy {
        ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { z -> ctx.assets.open("remote.html").use { it.copyTo(z) } } }.toByteArray()
    }

    /** The page may only load from and talk to the TV itself, and no other page may show it in a frame. */
    private fun page() = Response(200, "text/html; charset=utf-8", packedPage, headers = "Content-Encoding: gzip\r\n" +
        "Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' blob: data:; " +
        "connect-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'\r\n")

    override fun caller(req: Request): PhoneAuth.Phone? {
        val ticket = req.query["t"]
        if (req.path == "/api/file" && ticket != null) {
            val id = downloads.get(ticket)?.substringBefore('|') ?: return null
            return auth.phones().firstOrNull { it.id == id }
        }
        return auth.find(req.headers["x-key"], req.secure)
    }

    override fun refused(req: Request): Response = when {
        req.headers["x-key"] != null || req.query["k"] == null ->
            err(401, "This phone is not paired with the TV. Open Phone on the TV's home screen to pair it.")
        // An old phone app asks this first and only looks at the status. "200" makes it open the page,
        // which then says how to update. Nothing else is let through.
        req.path == "/api/info" -> json(JSONObject().put("ok", false).put("error", OLD_PHONE))
        else -> err(426, OLD_PHONE)
    }

    override fun route(req: Request, phone: PhoneAuth.Phone): Response {
        if (!req.secure && !prefs.browsersAllowed && req.path !in WITHOUT_BROWSERS)
            return err(403, "Web browsers can't control this TV (Orbit settings, Phone remote). Use the Orbit Remote app.")
        if (req.path in CHANGES && !req.isPost) return err(400, "Use POST")
        return when (req.path) {
            "/api/info" -> info()
            "/api/unpair" -> unpair(phone)
            "/api/handoff" -> handoff(phone)
            "/api/ticket" -> downloadTicket(phone, req.query["path"].orEmpty())
            "/api/cast" -> cast(req, phone)
            "/api/sources" -> sources()
            "/api/source" -> openSource(req.query["id"].orEmpty())
            "/api/apps" -> apps()
            "/api/icon" -> icon(req.query["pkg"] ?: return err(400, "pkg missing"))
            "/api/launch" -> launch(req.query["pkg"].orEmpty())
            "/api/key" -> key(req.query["key"].orEmpty())
            "/api/text" -> text(req.text(), req.query["mode"] == "append", req.query["enter"] == "1")
            "/api/url" -> openUrl(req.text().trim())
            "/api/upload" -> upload(req)
            "/api/browser" -> browser(req)
            "/api/agent" -> agent(req.isPost)
            "/api/running" -> json(TvSystem.runningApps(ctx))
            "/api/close" -> json(TvSystem.closeApp(ctx, req.query["pkg"].orEmpty()))
            "/api/clearram" -> json(TvSystem.clearRam(ctx))
            "/api/storage" -> json(TvSystem.storage(ctx))
            "/api/files" -> files(req.query["path"].orEmpty())
            "/api/file" -> download(req.query["t"]?.let { downloads.get(it)?.substringAfter('|') } ?: req.query["path"].orEmpty())
            "/api/thumb" -> thumb(req.query["path"].orEmpty())
            "/api/delete" -> delete(req.query["path"].orEmpty())
            "/api/openfile" -> openOnTv(req.query["path"].orEmpty())
            "/api/screen" -> screen(req.query["w"]?.toIntOrNull() ?: 640, req.query["q"]?.toIntOrNull() ?: 60)
            "/api/tap" -> tap(req)
            "/api/play" -> play(req)
            "/api/player" -> if (req.isPost) {
                if (Player.command(req.query["cmd"].orEmpty(), req.query["value"])) json(Player.status().put("ok", true))
                else err(409, "The player is not open on the TV")
            } else json(Player.status().put("ok", true))
            else -> err(404, "Not found")
        }
    }

    // ---------------------------------------------------------------- actions

    /**
     * With a random number (n) and the phone's ids (i), also proves that this TV is paired with that phone and
     * vouches for the certificate ([Proof.signTls]). The phone checks it before it sends its token.
     * "auth" 3 = encrypted connections; 2 = every phone has its own token.
     */
    private fun ping(req: Request): JSONObject {
        val o = JSONObject().put("ok", true).put("orbit", true).put("name", "Orbit TV (${Build.MODEL})")
        val fp = cert
        o.put("auth", if (fp.isEmpty()) 2 else 3)
        if (fp.isNotEmpty()) o.put("tls", Prefs.TLS_PORT).put("cert", fp)
        val ids = req.query["i"].orEmpty()
        val n = req.query["n"].orEmpty()
        auth.proof(ids, n) { Proof.sign(it, n, req.address) }?.let { (id, proof) -> o.put("id", id).put("proof", proof) }
        if (fp.isNotEmpty()) auth.proof(ids, n) { Proof.signTls(it, n, req.address, Prefs.TLS_PORT, fp) }?.let { o.put("vouch", it.second) }
        return o
    }

    /** Body: {"code":"482916","name":"Galaxy S25"}. Gives the phone its own token. */
    private fun pair(req: Request): Response {
        // JSON only: a web page the user happens to visit can't send that here without asking the TV first.
        if (req.method != "POST" || req.headers["content-type"]?.startsWith("application/json") != true) return err(400, "Use POST with JSON")
        if (!req.byAddress) return err(403, "Open this page with the TV's address, as shown on the TV")
        val j = try { JSONObject(req.text(1024)) } catch (e: Exception) { return err(400, "Bad request") }
        val code = j.optString("code").filter { it.isLetterOrDigit() }
        return when (val r = auth.pair(code, j.optString("name"), req.headers["x-key"], req.secure)) {
            is PhoneAuth.Result.Paired -> {
                Pairing.lastAt = SystemClock.elapsedRealtime()
                json(JSONObject().put("ok", true).put("id", r.phone.id).put("token", r.token))
            }
            PhoneAuth.Result.Wrong -> err(403, "That code is not right. Check the TV and try again.")
            PhoneAuth.Result.Closed -> err(403, "Open Phone on the TV's home screen. The code works only while it shows there.")
            PhoneAuth.Result.Locked -> err(429, "Too many wrong codes. On the TV, press Back and open Phone again for a new code.")
            PhoneAuth.Result.Full -> err(409, "The TV has ${PhoneAuth.MAX_PHONES} paired phones. Remove one in Settings, Phone remote.")
        }
    }

    /** "Forget this TV" on the phone. */
    private fun unpair(phone: PhoneAuth.Phone): Response {
        auth.remove(phone.id)
        return ok()
    }

    private fun handoff(phone: PhoneAuth.Phone): Response {
        val t = auth.ticketFor(phone) ?: return err(409, "Pair the app with the code on the TV")
        return json(JSONObject().put("ok", true).put("ticket", t))
    }

    /** A link to one file that works for a few minutes, so that the token never has to be in an address. */
    private fun downloadTicket(phone: PhoneAuth.Phone, path: String): Response {
        val f = Files.resolve(path) ?: return err(400, "Not allowed")
        if (!f.isFile) return err(404, "No such file")
        return json(JSONObject().put("ok", true).put("ticket", downloads.issue("${phone.id}|${f.path}")))
    }

    /** The Orbit Remote phone app that was built together with this Orbit. */
    private fun phoneApp(): Response = try {
        Response(200, "application/vnd.android.package-archive", ctx.assets.open(PHONE_APP).use { it.readBytes() }, name = PHONE_APP)
    } catch (e: IOException) { err(404, "This Orbit was built without the phone app") }

    private fun info() = json(
        JSONObject()
            .put("ok", true)
            .put("model", Build.MODEL)
            .put("accessibility", OrbitAccessibilityService.instance != null)
            .put("browser", BrowserLink.visible)
            .put("agent", Agent.state)
            .put("memory", TvSystem.memInfo())
            .put("screenW", TvSystem.screenSize(ctx).first)
            .put("screenH", TvSystem.screenSize(ctx).second)
    )

    private fun apps(): Response {
        val list = Apps.load(ctx, icons = false).filter { it.pkg !in prefs.hidden }
        val arr = JSONArray()
        for (a in list) arr.put(JSONObject().put("label", a.label).put("pkg", a.pkg))
        return json(JSONObject().put("ok", true).put("favourites", JSONArray(prefs.favourites)).put("apps", arr))
    }

    private fun icon(pkg: String): Response {
        val bytes = iconCache.getOrPut(pkg) {
            val d = if (Apps.isOwn(pkg)) ctx.getDrawable(Apps.iconFor(pkg))!! else try {
                ctx.packageManager.getApplicationIcon(pkg)
            } catch (e: PackageManager.NameNotFoundException) {
                return err(404, "No such app")
            }
            val bos = ByteArrayOutputStream()
            Apps.iconBitmap(d, 96).compress(Bitmap.CompressFormat.PNG, 100, bos)
            bos.toByteArray()
        }
        return Response(200, "image/png", bytes)
    }

    private fun sources(): Response {
        val arr = JSONArray()
        for (s in Sources.list(ctx)) {
            arr.put(JSONObject().put("id", s.id).put("label", s.label).put("kind", s.kind).put("live", s.live))
        }
        return json(JSONObject().put("ok", true).put("scanned", InputDetect.available).put("sources", arr))
    }

    private fun openSource(id: String): Response {
        val s = Sources.list(ctx).firstOrNull { it.id == id } ?: return err(404, "No such input")
        return if (Sources.open(ctx, s)) ok() else err(409, "Can't open ${s.label}")
    }

    private fun launch(pkg: String): Response =
        if (Apps.launch(ctx, pkg)) ok() else err(404, "App not found")

    private fun key(k: String): Response {
        // In Orbit Browser the arrows move its cursor (or go to the page in TV mode).
        if (BrowserLink.visible && k in BROWSER_KEYS) {
            BrowserLink.send(ctx, "key") { putExtra("key", k) }
            return ok()
        }
        val am = ctx.getSystemService(AudioManager::class.java)
        val vol = AudioManager.FLAG_SHOW_UI
        when (k) {
            "volup" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, vol)
            "voldown" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, vol)
            "mute" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, vol)
            "playpause" -> media(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "next" -> media(am, KeyEvent.KEYCODE_MEDIA_NEXT)
            "prev" -> media(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "rewind" -> media(am, KeyEvent.KEYCODE_MEDIA_REWIND)
            "forward" -> media(am, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            "home" -> {
                val acc = OrbitAccessibilityService.instance
                if (acc == null || !acc.global("home")) {
                    start(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
                }
            }
            "settings" -> start(Intent(Settings.ACTION_SETTINGS))
            else -> {
                // Real key presses through the agent work in every app; accessibility is the fallback.
                if (TvSystem.hasKey(k) && agentKey(k)) return ok()
                return when (k) {
                    "back", "recents", "notifications" -> withAccessibility { it.global(k) }
                    "up", "down", "left", "right", "ok" -> withAccessibility { it.dpad(k) }
                    else -> err(409, TvSystem.agentError())
                }
            }
        }
        return ok()
    }

    private fun media(am: AudioManager, code: Int) {
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun withAccessibility(action: (OrbitAccessibilityService) -> Boolean): Response {
        val acc = OrbitAccessibilityService.instance
            ?: return err(409, "Turn on \"Orbit phone remote\" in TV Settings > Device Preferences > Accessibility")
        return ok(action(acc))
    }

    private fun text(value: String, append: Boolean, enter: Boolean): Response {
        if (BrowserLink.visible) {
            BrowserLink.send(ctx, "text") { putExtra("text", value); putExtra("enter", enter); putExtra("append", append) }
            return ok()
        }
        val acc = OrbitAccessibilityService.instance
            ?: return err(409, "Turn on \"Orbit phone remote\" in TV Settings > Accessibility")
        return if (acc.typeText(value, append)) ok()
        else err(409, "No text box is selected on the TV. Select a search or text box first.")
    }

    private fun openUrl(raw: String): Response {
        if (raw.isEmpty()) return err(400, "Empty link")
        val url = BrowserLink.fixUrl(raw)
        // Web pages only. Other kinds of links could start things in any app on the TV.
        if (!WebUrl.ok(url)) return err(400, "Only web links can be opened")
        if (prefs.linksInBrowser) {
            BrowserLink.open(ctx, url)
            return ok()
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        return try {
            start(intent); ok()
        } catch (e: ActivityNotFoundException) {
            err(409, "No app on the TV can open this link")
        }
    }

    // ---------------------------------------------------------------- agent, files, screen

    @Volatile private var keyBusy = false

    /** Sends a key through the agent. Repeats that arrive while one is still running are dropped. */
    private fun agentKey(k: String): Boolean {
        if (!Agent.connected) return false
        if (keyBusy) return true
        keyBusy = true
        try { return TvSystem.key(ctx, k) } finally { keyBusy = false }
    }

    private fun agent(connect: Boolean): Response {
        if (connect && !Agent.connected) {
            Agent.connectAsync(ctx)
            Thread.sleep(1500)
        }
        return json(JSONObject().put("ok", true).put("state", Agent.state)
            .put("message", if (Agent.connected) "Full control is connected" else TvSystem.agentError()))
    }

    private fun files(path: String): Response {
        if (path.isEmpty()) {
            return json(JSONObject().put("ok", true).put("path", "").put("items", Files.toJson(Files.roots())))
        }
        val dir = Files.resolve(path) ?: return err(400, "Not allowed")
        if (!dir.isDirectory) return err(404, "Not a folder")
        val parent = dir.parentFile?.takeIf { Files.resolve(it.path) != null }?.path ?: ""
        return json(JSONObject().put("ok", true).put("path", dir.path).put("parent", parent)
            .put("writable", dir.canWrite()).put("items", Files.toJson(Files.list(dir))))
    }

    private fun download(path: String): Response {
        val f = Files.resolve(path) ?: return err(400, "Not allowed")
        if (!f.isFile) return err(404, "No such file")
        return Response(200, Files.mime(f), ByteArray(0), f)
    }

    private fun thumb(path: String): Response {
        val f = Files.resolve(path) ?: return err(400, "Not allowed")
        val b = Files.thumbnail(f, 200) ?: return err(404, "No preview")
        val bos = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, 70, bos)
        b.recycle()
        return Response(200, "image/jpeg", bos.toByteArray())
    }

    private fun delete(path: String): Response {
        val f = Files.resolve(path) ?: return err(400, "Not allowed")
        if (f == Files.internal.canonicalFile || Files.usbRoots().any { it.canonicalFile == f }) return err(400, "Not allowed")
        val done = if (f.isDirectory) f.deleteRecursively() else f.delete()
        return if (done) ok() else err(409, "Can't delete (USB drives are read-only for apps)")
    }

    private fun openOnTv(path: String): Response {
        val f = Files.resolve(path) ?: return err(400, "Not allowed")
        if (!f.isFile) return err(404, "No such file")
        return if (Files.open(ctx, f, f.parentFile?.listFiles()?.sortedBy { it.name.lowercase() } ?: emptyList())) ok()
        else err(409, "No app on the TV can open this file")
    }

    /** Plays a list of videos / songs on the TV. Body: one path per line. */
    private fun play(req: Request): Response {
        val paths = req.text().lines().map { it.trim() }.filter { it.isNotEmpty() }
            .mapNotNull { Files.resolve(it) }.filter { it.isFile && Files.kind(it) in setOf("video", "audio") }
            .map { it.path }
        if (paths.isEmpty()) return err(400, "Choose at least one video or song")
        Player.start(ctx, paths, req.query["index"]?.toIntOrNull() ?: 0,
            req.query["loop"]?.takeIf { it in setOf("off", "all", "one") } ?: "off", req.query["shuffle"] == "1")
        return json(JSONObject().put("ok", true).put("count", paths.size))
    }

    private fun screen(w: Int, q: Int): Response {
        val jpg = TvSystem.screenshot(ctx, w, q) ?: return err(409, TvSystem.agentError())
        return Response(200, "image/jpeg", jpg)
    }

    /** Tap / swipe on the TV screen, in TV pixels. */
    private fun tap(req: Request): Response {
        val x = req.query["x"]?.toIntOrNull() ?: return err(400, "x missing")
        val y = req.query["y"]?.toIntOrNull() ?: return err(400, "y missing")
        val x2 = req.query["x2"]?.toIntOrNull()
        val y2 = req.query["y2"]?.toIntOrNull()
        val done = if (x2 != null && y2 != null) TvSystem.swipe(ctx, x, y, x2, y2, req.query["ms"]?.toIntOrNull() ?: 300)
        else TvSystem.tap(ctx, x, y)
        return if (done) ok() else err(409, TvSystem.agentError())
    }

    /** Phone touchpad / browser buttons for Orbit Browser. */
    private fun browser(req: Request): Response {
        val cmd = req.query["cmd"].orEmpty()
        if (cmd == "open") {
            BrowserLink.open(ctx, req.query["url"]?.let { BrowserLink.fixUrl(it) })
            return ok()
        }
        if (!BrowserLink.visible) return err(409, "Orbit Browser is not open on the TV")
        if (cmd !in setOf("move", "click", "scroll", "forward", "reload", "start", "close", "focusurl")) return err(400, "Unknown command")
        BrowserLink.send(ctx, cmd) {
            putExtra("dx", distance(req.query["dx"]))
            putExtra("dy", distance(req.query["dy"]))
        }
        return ok()
    }

    private fun distance(s: String?) = s?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(-10_000f, 10_000f) ?: 0f

    /** Screen sharing: from here on the connection carries the phone's picture, see [Cast]. */
    private fun cast(req: Request, phone: PhoneAuth.Phone): Response =
        if (!req.secure) err(403, "Update the Orbit Remote app to share the screen")
        else Response(200, "application/octet-stream", ByteArray(0), takeOver = { Cast.show(ctx, it, phone.name.removeSuffix(" (app)")) })

    private fun upload(req: Request): Response {
        val target = req.query["dir"]?.takeIf { it.isNotBlank() }
        val dir = if (target != null) Files.resolve(target)?.takeIf { it.isDirectory } ?: return err(400, "Not allowed")
        else Files.receivedDir()
        if (!dir.canWrite()) return err(500, "Orbit has no storage permission on the TV")
        if (req.body.length <= 0) return err(400, "Empty file")
        if (req.body.length > dir.usableSpace - 100L * 1024 * 1024) return err(507, "Not enough free space on the TV")

        val safe = (req.query["name"] ?: "file").replace(Regex("[^A-Za-z0-9._ ()-]"), "_").take(120)
            .ifBlank { "file" }
        // Written under another name first, so a broken transfer never leaves half a file behind that looks whole.
        val part = File.createTempFile(PART, ".part", dir)
        val f: File
        try {
            if (part.outputStream().use { req.body.copyTo(it, 64 * 1024) } < req.body.length) return err(400, "Upload interrupted")
            f = synchronized(this) { freeName(dir, safe).also { if (!part.renameTo(it)) return err(500, "Can't save the file on the TV") } }
        } finally {
            part.delete()
        }
        toast("Received ${f.name}")
        if (req.query["open"] == "1" && !Files.open(ctx, f, f.parentFile?.listFiles()?.sortedBy { it.name.lowercase() } ?: emptyList()))
            toast("Saved to ${dir.name} (no app on the TV opens .${f.extension} files)")
        return json(JSONObject().put("ok", true).put("name", f.name))
    }

    /** "film.mp4", or "film (1).mp4" when that is taken. */
    private fun freeName(dir: File, name: String): File {
        var f = File(dir, name)
        var n = 1
        while (f.exists()) f = File(dir, "${name.substringBeforeLast('.')} (${n++})" + if ('.' in name) "." + name.substringAfterLast('.') else "")
        return f
    }

    // ---------------------------------------------------------------- helpers

    private fun start(i: Intent) = ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun toast(msg: String) = main.post { Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show() }

    companion object {
        private const val TAG = "OrbitServer"
        /** What a browser may still do when browsers are turned off: pass the pairing on to the app, or end it. */
        private val WITHOUT_BROWSERS = setOf("/api/info", "/api/handoff", "/api/unpair")
        /** Calls that do something. Only with POST, which a link or a picture on some page can't send. */
        private val CHANGES = setOf(
            "/api/unpair", "/api/handoff", "/api/ticket", "/api/source", "/api/launch", "/api/key",
            "/api/text", "/api/url", "/api/upload", "/api/browser", "/api/close", "/api/clearram",
            "/api/delete", "/api/openfile", "/api/tap", "/api/play", "/api/cast",
        )
        private const val PART = ".orbit-"
        const val PHONE_APP = "OrbitRemote.apk"
        /** For pages and phone apps from before every phone had its own token. They show this text as it is. */
        const val OLD_PHONE = "Orbit on the TV was updated. Update the Orbit Remote app (or reload this page), then pair once more."
        private val BROWSER_KEYS = setOf("up", "down", "left", "right", "ok", "back")
    }
}
