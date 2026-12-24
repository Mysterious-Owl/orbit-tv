package dev.orbit.launcher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.concurrent.thread

/**
 * Tiny HTTP server for the phone remote page. Every /api call needs the PIN
 * shown on the TV (query ?k=PIN or header X-Key).
 */
class RemoteServer(private val ctx: Context, private val port: Int) {

    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(6)
    private val iconCache = ConcurrentHashMap<String, ByteArray>()
    private val prefs = Prefs(ctx)
    @Volatile private var socket: ServerSocket? = null
    @Volatile private var failedPins = 0
    @Volatile private var lockedUntil = 0L

    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port))
        socket = ss
        thread(name = "orbit-http", isDaemon = true) {
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (e: IOException) { break }
                try {
                    pool.execute { handle(s) }
                } catch (e: RejectedExecutionException) {
                    s.close()
                }
            }
        }
    }

    fun stop() {
        try { socket?.close() } catch (_: IOException) {}
        pool.shutdownNow()
    }

    // ---------------------------------------------------------------- HTTP plumbing

    private class Request(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: InputStream,
        val length: Long,
    ) {
        fun text(max: Int = 64 * 1024): String {
            if (length > max) throw IllegalArgumentException("Text too long")
            val buf = ByteArray(length.toInt())
            var off = 0
            while (off < buf.size) {
                val n = body.read(buf, off, buf.size - off)
                if (n < 0) break
                off += n
            }
            return String(buf, 0, off, Charsets.UTF_8)
        }
    }

    /** A reply; [file] is streamed from disk instead of [body] (downloads of big files). */
    private class Response(val status: Int, val type: String, val body: ByteArray, val file: File? = null)

    private fun json(obj: Any, status: Int = 200) =
        Response(status, "application/json; charset=utf-8", obj.toString().toByteArray())

    private fun ok(done: Boolean = true) = json(JSONObject().put("ok", done))
    private fun err(status: Int, msg: String) = json(JSONObject().put("ok", false).put("error", msg), status)

    private fun handle(s: Socket) {
        s.use {
            try {
                s.soTimeout = 60_000
                val input = BufferedInputStream(s.getInputStream())
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: return
                    if (line.isEmpty()) break
                    val i = line.indexOf(':')
                    if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
                }
                val target = parts[1]
                val req = Request(
                    method = parts[0].uppercase(),
                    path = target.substringBefore('?'),
                    query = parseQuery(target.substringAfter('?', "")),
                    headers = headers,
                    body = input,
                    length = headers["content-length"]?.toLongOrNull() ?: 0L,
                )
                val resp = try {
                    route(req)
                } catch (e: Exception) {
                    Log.w(TAG, "Request failed: ${req.path}", e)
                    err(500, e.message ?: "Error")
                }
                val out = java.io.BufferedOutputStream(s.getOutputStream(), 64 * 1024)
                val f = resp.file
                val length = f?.length() ?: resp.body.size.toLong()
                val disposition = if (f != null)
                    "Content-Disposition: attachment; filename*=UTF-8''" + Uri.encode(f.name) + "\r\n" else ""
                val head = "HTTP/1.1 ${resp.status} ${reason(resp.status)}\r\n" +
                    "Content-Type: ${resp.type}\r\n" +
                    "Content-Length: $length\r\n" + disposition +
                    "Cache-Control: no-store\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(head.toByteArray(Charsets.ISO_8859_1))
                if (f != null) f.inputStream().use { it.copyTo(out, 64 * 1024) } else out.write(resp.body)
                out.flush()
            } catch (e: Exception) {
                Log.w(TAG, "Connection error", e)
            }
        }
    }

    private fun readLine(inp: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = inp.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 8192) throw IOException("Header line too long")
        }
    }

    private fun parseQuery(q: String): Map<String, String> =
        q.split('&').filter { it.isNotEmpty() }.associate {
            val k = it.substringBefore('=')
            val v = it.substringAfter('=', "")
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }

    private fun reason(code: Int) = when (code) {
        200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 404 -> "Not Found"
        409 -> "Conflict"; 413 -> "Payload Too Large"; 429 -> "Too Many Requests"
        507 -> "Insufficient Storage"; else -> "Error"
    }

    // ---------------------------------------------------------------- routing

    private fun authorized(req: Request): Response? {
        val now = SystemClock.elapsedRealtime()
        if (now < lockedUntil) return err(429, "Too many wrong PINs. Wait a minute.")
        val key = req.query["k"] ?: req.headers["x-key"]
        if (key == prefs.pin) {
            failedPins = 0
            return null
        }
        if (++failedPins >= 10) {
            failedPins = 0
            lockedUntil = now + 60_000
        }
        return err(401, "Wrong PIN")
    }

    private fun route(req: Request): Response {
        when (req.path) {
            "/", "/index.html" -> return Response(
                200, "text/html; charset=utf-8", ctx.assets.open("remote.html").use { it.readBytes() }
            )
            // No PIN: lets the phone app recognise an Orbit TV while scanning the network.
            "/api/ping" -> return json(JSONObject().put("ok", true).put("orbit", true).put("name", "Orbit TV (${Build.MODEL})"))
        }
        if (!req.path.startsWith("/api/")) return err(404, "Not found")
        authorized(req)?.let { return it }

        val isPost = req.method == "POST" || req.method == "PUT"
        return when (req.path) {
            "/api/info" -> info()
            "/api/debug/sources" -> json(SourceProbe.probe(ctx).put("ok", true))
            "/api/sources" -> sources()
            "/api/source" -> if (isPost) openSource(req.query["id"].orEmpty()) else err(400, "Use POST")
            "/api/apps" -> apps()
            "/api/icon" -> icon(req.query["pkg"] ?: return err(400, "pkg missing"))
            "/api/launch" -> if (isPost) launch(req.query["pkg"].orEmpty()) else err(400, "Use POST")
            "/api/key" -> if (isPost) key(req.query["key"].orEmpty()) else err(400, "Use POST")
            "/api/text" -> if (isPost) text(req.text(), req.query["mode"] == "append", req.query["enter"] == "1") else err(400, "Use POST")
            "/api/url" -> if (isPost) openUrl(req.text().trim()) else err(400, "Use POST")
            "/api/upload" -> if (isPost) upload(req) else err(400, "Use POST")
            "/api/browser" -> if (isPost) browser(req) else err(400, "Use POST")
            "/api/agent" -> agent(isPost)
            "/api/running" -> json(TvSystem.runningApps(ctx))
            "/api/close" -> if (isPost) json(TvSystem.closeApp(ctx, req.query["pkg"].orEmpty())) else err(400, "Use POST")
            "/api/clearram" -> if (isPost) json(TvSystem.clearRam(ctx)) else err(400, "Use POST")
            "/api/storage" -> json(TvSystem.storage(ctx))
            "/api/files" -> files(req.query["path"].orEmpty())
            "/api/file" -> download(req.query["path"].orEmpty())
            "/api/thumb" -> thumb(req.query["path"].orEmpty())
            "/api/delete" -> if (isPost) delete(req.query["path"].orEmpty()) else err(400, "Use POST")
            "/api/openfile" -> if (isPost) openOnTv(req.query["path"].orEmpty()) else err(400, "Use POST")
            "/api/screen" -> screen(req.query["w"]?.toIntOrNull() ?: 640, req.query["q"]?.toIntOrNull() ?: 60)
            "/api/tap" -> if (isPost) tap(req) else err(400, "Use POST")
            "/api/play" -> if (isPost) play(req) else err(400, "Use POST")
            "/api/player" -> if (isPost) {
                if (Player.command(req.query["cmd"].orEmpty(), req.query["value"])) json(Player.status().put("ok", true))
                else err(409, "The player is not open on the TV")
            } else json(Player.status().put("ok", true))
            else -> err(404, "Not found")
        }
    }

    // ---------------------------------------------------------------- actions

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
        if (prefs.linksInBrowser) {
            BrowserLink.open(ctx, BrowserLink.fixUrl(raw))
            return ok()
        }
        val url = when {
            raw.contains("://") -> raw
            raw.contains(' ') || !raw.contains('.') ->
                "https://www.google.com/search?q=" + Uri.encode(raw)
            else -> "https://$raw"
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
        val t = SystemClock.elapsedRealtime()
        try { return TvSystem.key(ctx, k) } finally {
            keyBusy = false
            android.util.Log.i("OrbitKey", "$k took ${SystemClock.elapsedRealtime() - t} ms")
        }
    }

    private fun agent(connect: Boolean): Response {
        if (connect && !Agent.connected) {
            Agent.connectAsync(ctx)
            Thread.sleep(1500)
        }
        return json(JSONObject().put("ok", true).put("state", Agent.state)
            .put("message", if (Agent.connected) "Orbit Agent is connected" else TvSystem.agentError()))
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
            putExtra("dx", req.query["dx"]?.toFloatOrNull() ?: 0f)
            putExtra("dy", req.query["dy"]?.toFloatOrNull() ?: 0f)
        }
        return ok()
    }

    private fun upload(req: Request): Response {
        val target = req.query["dir"]?.takeIf { it.isNotBlank() }
        val dir = if (target != null) Files.resolve(target)?.takeIf { it.isDirectory } ?: return err(400, "Not allowed")
        else Files.receivedDir()
        if (!dir.canWrite()) return err(500, "Orbit has no storage permission on the TV")
        if (req.length <= 0) return err(400, "Empty file")
        if (req.length > dir.usableSpace - 100L * 1024 * 1024) return err(507, "Not enough free space on the TV")

        val safe = (req.query["name"] ?: "file").replace(Regex("[^A-Za-z0-9._ ()-]"), "_").take(120)
            .ifBlank { "file" }
        var f = File(dir, safe)
        var n = 1
        while (f.exists()) {
            f = File(dir, "${safe.substringBeforeLast('.')} ($n)" +
                (if (safe.contains('.')) "." + safe.substringAfterLast('.') else ""))
            n++
        }

        var copied = 0L
        FileOutputStream(f).use { out ->
            val buf = ByteArray(64 * 1024)
            while (copied < req.length) {
                val r = req.body.read(buf, 0, minOf(buf.size.toLong(), req.length - copied).toInt())
                if (r < 0) break
                out.write(buf, 0, r)
                copied += r
            }
        }
        if (copied < req.length) {
            f.delete()
            return err(400, "Upload interrupted")
        }
        toast("Received ${f.name}")
        if (req.query["open"] == "1" && !Files.open(ctx, f, f.parentFile?.listFiles()?.sortedBy { it.name.lowercase() } ?: emptyList())) openFile(f)
        return json(JSONObject().put("ok", true).put("name", f.name))
    }

    private fun openFile(f: File) {
        val ext = f.extension.lowercase()
        val mime = if (ext == "apk") "application/vnd.android.package-archive"
        else MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            start(intent)
        } catch (e: ActivityNotFoundException) {
            toast("Saved to Downloads/Orbit (no app on the TV opens .$ext files)")
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun start(i: Intent) = ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun toast(msg: String) = main.post { Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show() }

    private fun isInstalled(pkg: String) = try {
        ctx.packageManager.getPackageInfo(pkg, 0); true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    companion object {
        private const val TAG = "OrbitServer"
        private val BROWSER_KEYS = setOf("up", "down", "left", "right", "ok", "back")
    }
}
