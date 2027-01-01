package dev.orbit.launcher

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.Semaphore
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * Small HTTP server with two doors: an encrypted one for the phone app and a plain one for web browsers, which
 * don't accept a certificate the TV made itself. What it serves is up to the subclass ([RemoteServer]).
 * Sleeps completely while nobody is connected.
 */
abstract class HttpServer {

    // Threads mostly wait here; at most WORKERS requests of paired phones really work at the same time.
    private val pool = ThreadPoolExecutor(0, 64, 20, TimeUnit.SECONDS, SynchronousQueue())
    private val work = Semaphore(WORKERS)
    private val lobby = Lobby<Socket>(40, 12, LOBBY_MS, SystemClock::elapsedRealtime, ::hangUp)
    /** Ends connections that stay in the lobby too long. Its thread only exists while there are any. */
    private val janitor = ScheduledThreadPoolExecutor(1).apply { setKeepAliveTime(1, TimeUnit.SECONDS); allowCoreThreadTimeOut(true) }
    private val connections: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val doors = ArrayList<ServerSocket>()

    /** Opens a door on [port]; encrypted when there is a [tls] context. Throws when the port is taken. */
    @Synchronized protected fun listen(port: Int, tls: SSLContext?) {
        if (pool.isShutdown) return
        val door = ServerSocket()
        door.reuseAddress = true
        door.bind(InetSocketAddress(port))
        doors += door
        thread(name = "orbit-http-$port", isDaemon = true) {
            while (!door.isClosed) {
                val s = try { door.accept() } catch (e: IOException) { if (door.isClosed) break; Thread.sleep(200); continue }
                try {
                    if (!lobby.enter(s, s.inetAddress?.hostAddress.orEmpty())) { s.close(); continue }
                    janitor.schedule(lobby::expire, LOBBY_MS + 100, TimeUnit.MILLISECONDS)
                    connections += s
                    pool.execute { handle(s, tls) }
                } catch (e: Exception) {   // no thread left, or already gone
                    forget(s)
                }
            }
        }
    }

    @Synchronized open fun stop() {
        for (d in doors) try { d.close() } catch (_: IOException) {}
        pool.shutdownNow()
        janitor.shutdownNow()
        connections.forEach(::hangUp)
    }

    private fun forget(s: Socket) {
        lobby.leave(s)
        connections -= s
        hangUp(s)
    }

    // ---------------------------------------------------------------- what the subclass decides

    /** What works without being paired, or null. */
    protected abstract fun open(req: Request): Response?
    /** The paired phone that sent this, or null. */
    protected abstract fun caller(req: Request): PhoneAuth.Phone?
    protected abstract fun refused(req: Request): Response
    protected abstract fun route(req: Request, phone: PhoneAuth.Phone): Response

    // ---------------------------------------------------------------- requests and replies

    class Request(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: Body,
        val secure: Boolean,       // came over the encrypted connection
        val address: String,       // where the phone reached the TV
        val byAddress: Boolean,    // see [HttpHead.byAddress]
    ) {
        val isPost get() = method == "POST" || method == "PUT"

        fun text(max: Int = 64 * 1024): String {
            if (body.length > max) throw IllegalArgumentException("Text too long")
            return String(body.readBytes(), Charsets.UTF_8)
        }
    }

    /** A reply; [file] is streamed from disk instead of [body]. With [takeOver] the connection is used for something else afterwards. */
    class Response(
        val status: Int,
        val type: String,
        val body: ByteArray,
        val file: File? = null,
        val name: String? = file?.name,
        val headers: String = "",
        val takeOver: ((Link) -> Unit)? = null,
    )

    /** A connection that outlives its request (screen sharing). */
    class Link(private val raw: Socket, private val socket: Socket, val input: InputStream) {
        fun timeout(ms: Int) { socket.soTimeout = ms }
        /** Ends it from any thread, also the main one: says no goodbye, so nothing is sent. */
        fun hangUp() = hangUp(raw)
        /** For the thread that reads [input]: also frees what the encryption used. */
        fun close() { hangUp(raw); try { socket.close() } catch (_: Exception) {} }
    }

    protected fun json(obj: Any, status: Int = 200) =
        Response(status, "application/json; charset=utf-8", obj.toString().toByteArray())
    protected fun ok(done: Boolean = true) = json(JSONObject().put("ok", done))
    protected fun err(status: Int, msg: String) = json(JSONObject().put("ok", false).put("error", msg), status)

    // ---------------------------------------------------------------- one connection

    private fun handle(raw: Socket, tls: SSLContext?) {
        var socket = raw
        var taken = false
        try {
            raw.tcpNoDelay = true
            raw.soTimeout = STRANGER_MS   // short until the phone has shown its token; the lobby also ends the whole wait
            if (tls != null) socket = encrypt(raw, tls)
            val input = BufferedInputStream(socket.getInputStream())
            val out = BufferedOutputStream(socket.getOutputStream(), 32 * 1024)
            var known = false
            while (true) {
                val head = HttpHead.read(input) ?: return
                if (known) socket.soTimeout = PHONE_MS
                val body = Body(input, head.length ?: return)
                val req = Request(
                    method = head.method,
                    path = head.target.substringBefore('?'),
                    query = parseQuery(head.target.substringAfter('?', "")),
                    headers = head.headers,
                    body = body,
                    secure = tls != null,
                    address = socket.localAddress?.hostAddress.orEmpty().substringBefore('%').removePrefix("::ffff:"),
                    byAddress = head.byAddress,
                )
                var working = false
                try {
                    val resp = try {
                        if (!head.sameOrigin) err(403, "Not allowed from another page")
                        else open(req).also { known = false } ?: caller(req).let { phone ->
                            if (phone == null) { known = false; refused(req) }
                            else {
                                known = true
                                lobby.leave(raw)
                                socket.soTimeout = PHONE_MS
                                working = work.tryAcquire(30, TimeUnit.SECONDS)
                                if (working) route(req, phone) else err(503, "The TV is busy, try again")
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Request failed: ${req.path}", e)   // the details stay on the TV
                        err(500, "That did not work on the TV")
                    }
                    // Ready for the next request on the same connection: saves the phone a new handshake for every key.
                    val stay = known && resp.takeOver == null && pool.activeCount < MAX_OPEN &&
                        !head.headers["connection"].equals("close", ignoreCase = true) && body.skipRest()
                    reply(out, resp, stay)
                    if (resp.takeOver != null) {
                        taken = true
                        connections -= raw
                        resp.takeOver.invoke(Link(raw, socket, input))
                        return
                    }
                    if (!stay) return
                } finally {
                    if (working) work.release()
                }
                socket.soTimeout = IDLE_MS
            }
        } catch (e: Exception) {
            Log.i(TAG, "Connection ended: $e")
        } finally {
            if (taken) lobby.leave(raw)
            else {
                try { socket.close() } catch (_: Exception) {}
                forget(raw)
            }
        }
    }

    private fun encrypt(raw: Socket, tls: SSLContext): SSLSocket {
        val s = tls.socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket
        s.useClientMode = false
        s.enabledProtocols = s.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
        s.soTimeout = STRANGER_MS
        s.startHandshake()
        return s
    }

    private fun reply(out: OutputStream, resp: Response, stay: Boolean) {
        val f = resp.file
        val length = f?.length() ?: resp.body.size.toLong()
        val head = "HTTP/1.1 ${resp.status} ${reason(resp.status)}\r\n" +
            "Content-Type: ${resp.type}\r\n" +
            "Content-Length: $length\r\n" +
            (if (resp.name != null) "Content-Disposition: attachment; filename*=UTF-8''" + Uri.encode(resp.name) + "\r\n" else "") +
            resp.headers +
            "Cache-Control: no-store\r\n" +
            "Referrer-Policy: no-referrer\r\n" +
            "X-Content-Type-Options: nosniff\r\n" +
            "X-Frame-Options: DENY\r\n" +
            (if (stay) "Connection: keep-alive\r\nKeep-Alive: timeout=${IDLE_MS / 1000 - 2}\r\n\r\n" else "Connection: close\r\n\r\n")
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        if (f == null) out.write(resp.body)
        else f.inputStream().use {
            // Exactly as much as announced, or the next reply on this connection would be misread.
            if (Body(it, length).copyTo(out, 64 * 1024) != length) throw IOException("File changed while sending")
        }
        out.flush()
    }

    private fun parseQuery(q: String): Map<String, String> =
        q.split('&').filter { it.isNotEmpty() }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }

    private fun reason(code: Int) = when (code) {
        200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"
        409 -> "Conflict"; 426 -> "Upgrade Required"; 429 -> "Too Many Requests"
        503 -> "Busy"; 507 -> "Insufficient Storage"; else -> "Error"
    }

    companion object {
        private const val TAG = "OrbitServer"
        private const val WORKERS = 6
        private const val MAX_OPEN = 32          // above this many connections, none is kept for a next request
        private const val LOBBY_MS = 15_000L
        private const val STRANGER_MS = 5_000
        private const val PHONE_MS = 60_000
        private const val IDLE_MS = 20_000

        private fun hangUp(s: Socket) { try { s.close() } catch (_: Exception) {} }
    }
}
