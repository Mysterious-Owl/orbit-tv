package dev.orbit.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import dev.orbit.shared.Pin
import dev.orbit.shared.Proof
import dev.orbit.shared.Proof.toHex
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket

/** A TV running Orbit, found on the Wi-Fi. [port] is the plain one, used only to find out who is there. */
data class TvAddress(val name: String, val host: String, val port: Int = 8080)

/** The encrypted way to a TV: everything that matters goes here. [pin] accepts that TV's certificate and no other. */
class TvLink(val host: String, val port: Int, cert: String) {
    val base = "https://$host:$port"
    val pin: Pin = synchronized(pins) { pins.getOrPut(cert) { Pin(cert) } }
    val saved get() = "$port:${pin.cert}"

    companion object {
        private val pins = HashMap<String, Pin>()   // one for each TV, so that connections are used again
    }
}

/**
 * The TV this phone is paired with. Pairing gives the phone its own token and an id for it; both are
 * kept per address, so switching back to another TV needs no code. Next to them: the TV's certificate.
 */
object TvStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("tv", Context.MODE_PRIVATE)

    fun current(ctx: Context): TvAddress? {
        val p = sp(ctx)
        val host = p.getString("host", null) ?: return null
        return TvAddress(p.getString("name", "TV")!!, host, p.getInt("port", 8080))
    }

    fun token(ctx: Context, host: String): String? = sp(ctx).getString("token@$host", null)
    fun link(ctx: Context, host: String): TvLink? = sp(ctx).getString("tls@$host", null)?.split(':')?.let { (port, cert) ->
        port.toIntOrNull()?.let { TvLink(host, it, cert) }
    }
    fun id(ctx: Context, host: String): String? = sp(ctx).getString("id@$host", null)

    /** The ids this phone has on all its TVs. They only tell a TV which proof to send. */
    fun ids(ctx: Context): String = sp(ctx).all.filterKeys { it.startsWith("id@") }.values.joinToString(",")

    /** True after an update from the version that used the 6-digit PIN for everything. */
    fun fromPinTimes(ctx: Context) = sp(ctx).contains("pin")

    fun select(ctx: Context, tv: TvAddress) {
        sp(ctx).edit().putString("host", tv.host).putInt("port", tv.port).putString("name", tv.name).apply()
    }

    fun link(ctx: Context, link: TvLink) = sp(ctx).edit().putString("tls@${link.host}", link.saved).apply()

    /** The TV at this address showed another certificate: ask who it is before the next call. */
    fun unlink(ctx: Context, host: String) = sp(ctx).edit().remove("tls@$host").apply()

    fun save(ctx: Context, tv: TvAddress, link: TvLink, id: String, token: String) {
        val e = sp(ctx).edit()
        sp(ctx).all.keys.filter { it == "pin" || it.startsWith("pin@") || it.startsWith("key@") }.forEach { e.remove(it) }
        e.putString("id@${tv.host}", id).putString("token@${tv.host}", token).putString("tls@${tv.host}", link.saved).apply()
        select(ctx, tv)
    }

    /** Unpair: drops the TV and everything remembered about it. */
    fun forget(ctx: Context) {
        val host = sp(ctx).getString("host", null)
        sp(ctx).edit().remove("host").remove("token@$host").remove("id@$host").remove("tls@$host").remove("pin").remove("pin@$host").remove("key@$host").apply()
    }

    /** The TV, which had proved who it is, refused this token (the phone was removed there). */
    fun rejected(ctx: Context, host: String, token: String?) {
        if (token != null && token(ctx, host) == token) sp(ctx).edit().remove("token@$host").remove("id@$host").apply()
    }

    /**
     * [tv] proved that it is a TV this phone paired with, but at another address (the router gave it
     * a new one): move the pairing to the new address.
     */
    fun moved(ctx: Context, tv: TvAddress, id: String) {
        val p = sp(ctx)
        val old = p.all.entries.firstOrNull { (k, v) -> k.startsWith("id@") && v == id }?.key?.removePrefix("id@") ?: return
        if (old == tv.host) return
        p.edit().putString("id@${tv.host}", id).putString("token@${tv.host}", p.getString("token@$old", null))
            .remove("id@$old").remove("token@$old").remove("tls@$old").remove("tls@${tv.host}").apply()
        if (p.getString("host", null) == old) select(ctx, tv)
    }

    fun tokenOfId(ctx: Context, id: String): String? {
        val p = sp(ctx)
        val host = p.all.entries.firstOrNull { (k, v) -> k.startsWith("id@") && v == id }?.key?.removePrefix("id@") ?: return null
        return p.getString("token@$host", null)
    }
}

/** What the TV at an address turned out to be. */
enum class TvState {
    OK,         // proved that it is the TV this phone is paired with; its certificate is known now
    SILENT,     // nothing answers
    TOO_OLD,    // Orbit from before the encrypted connection
    STRANGER,   // an Orbit TV, but not paired with this phone (any more), or another device
}

/**
 * Blocking calls to the TV. Call from a background thread.
 * Only "who is there" ([ping]) goes over the plain connection. All the rest is encrypted, to a TV whose certificate
 * was vouched for with the secret from pairing ([Proof.signTls]). There is no way back to the plain connection.
 */
object TvApi {
    private class Ping(val name: String, val ip: String, val auth: Int, val id: String, val nonce: String,
        val link: TvLink?, val vouch: String)

    /** Asks who is there. Sends nothing secret. */
    private fun ping(ctx: Context, host: String, port: Int, timeoutMs: Int): Ping? = try {
        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }.toHex()
        val ip = InetAddress.getByName(host).hostAddress ?: host   // the TV signs the address, not a name for it
        val c = open("http://$ip:$port/api/ping?n=$nonce&i=${TvStore.ids(ctx)}", null, timeoutMs, timeoutMs * 2)
        try {
            if (c.responseCode != 200) null
            else JSONObject(text(c.inputStream)).takeIf { it.optBoolean("ok") }?.let { j ->
                val cert = j.optString("cert")
                val tls = j.optInt("tls")
                val link = if (CERT.matches(cert) && tls in 1..65535) TvLink(ip, tls, cert) else null
                Ping(j.optString("name").take(60).ifEmpty { "Orbit TV" }, ip, j.optInt("auth"), j.optString("id"), nonce, link, j.optString("vouch"))
            }
        } finally { c.disconnect() }
    } catch (_: Exception) { null }

    /** True when a TV this phone is paired with vouches for the certificate in this answer. */
    private fun proved(ctx: Context, p: Ping): Boolean {
        val token = TvStore.tokenOfId(ctx, p.id) ?: return false
        val link = p.link ?: return false
        return Proof.same(Proof.signTls(Proof.key(token), p.nonce, p.ip, link.port, link.pin.cert), p.vouch)
    }

    /** The Orbit TV at this address, or null. A paired TV is recognised even after its address changed. */
    fun find(ctx: Context, host: String, port: Int = 8080, timeoutMs: Int = 600): TvAddress? {
        val p = ping(ctx, host, port, timeoutMs) ?: return null
        return TvAddress(p.name, p.ip, port).also { if (proved(ctx, p)) TvStore.moved(ctx, it, p.id) }
    }

    /** Makes the TV prove who it is, and remembers its certificate. */
    fun check(ctx: Context, tv: TvAddress): TvState {
        val p = ping(ctx, tv.host, tv.port, 3000) ?: return TvState.SILENT
        val link = p.link
        if (p.auth < 3 || link == null) return TvState.TOO_OLD
        if (p.id != TvStore.id(ctx, tv.host) || !proved(ctx, p)) return TvState.STRANGER
        TvStore.link(ctx, link)
        return TvState.OK
    }

    fun tooOld(tv: TvAddress) = "Orbit on ${tv.name} is too old for this app. Update Orbit on the TV first."

    /** Pairs with the code on the TV (or the one-time ticket of an "Open in the app" link). Returns the error text or null. */
    fun pair(ctx: Context, tv: TvAddress, secret: String): String? = try {
        val link = ping(ctx, tv.host, tv.port, 3000)?.link ?: throw IOException()
        val c = open("${link.base}/api/pair", link, 3000, 10_000)
        c.requestMethod = "POST"
        c.setRequestProperty("Content-Type", "application/json")
        // Pairing again: the TV replaces the old entry. Only sent to a TV that has just proved itself.
        if (check(ctx, tv) == TvState.OK && TvStore.link(ctx, tv.host)?.saved == link.saved) c.setRequestProperty("X-Key", TvStore.token(ctx, tv.host))
        send(c, JSONObject().put("code", secret).put("name", deviceName(ctx)).toString().toByteArray())
        if (c.responseCode == 200) {
            val j = JSONObject(text(c.inputStream))
            TvStore.save(ctx, tv, link, j.getString("id"), j.getString("token"))
            null
        } else errorText(c)
    } catch (_: Exception) { "${tv.name} is not answering." }

    private fun deviceName(ctx: Context) =
        (Settings.Global.getString(ctx.contentResolver, "device_name")?.takeIf { it.isNotBlank() } ?: Build.MODEL).take(34) + " (app)"

    // ------------------------------------------------------------------ calls to the paired TV

    /** The paired TV, this phone's token for it, and the encrypted way there. */
    private class Access(val tv: TvAddress, val token: String, val link: TvLink)

    /** Runs [call] with access to the paired TV. Returns the error text or null. */
    private fun withTv(ctx: Context, call: (Access) -> String?): String? {
        val tv = TvStore.current(ctx) ?: return "No TV connected. Open Orbit Remote first."
        val token = TvStore.token(ctx, tv.host) ?: return "Open Orbit Remote to pair with ${tv.name} again"
        if (TvStore.link(ctx, tv.host) == null) when (check(ctx, tv)) {
            TvState.OK -> {}
            TvState.SILENT -> return "TV not reachable (${tv.host})"
            TvState.TOO_OLD -> return tooOld(tv)
            TvState.STRANGER -> return "${tv.name} does not know this phone. Open Orbit Remote to pair again"
        }
        return try {
            call(Access(tv, token, TvStore.link(ctx, tv.host) ?: return "TV not reachable (${tv.host})"))
        } catch (e: SSLException) {
            // Another device, or a TV that was set up again. Nothing was sent to it.
            if (e is SSLHandshakeException) TvStore.unlink(ctx, tv.host)
            "${tv.name} did not prove who it is. Open Orbit Remote to connect again"
        } catch (_: IOException) { "TV not reachable (${tv.host})" }
        catch (e: Exception) { e.message ?: "That did not work" }
    }

    private fun connect(a: Access, path: String, readMs: Int) =
        open(a.link.base + path, a.link, 3000, readMs).apply { setRequestProperty("X-Key", a.token) }

    /** POST to an API path, e.g. "/api/key?key=volup". Returns the error text or null. */
    fun post(ctx: Context, path: String, body: String? = null): String? = withTv(ctx) { a ->
        val c = connect(a, path, 15_000)
        c.requestMethod = "POST"
        send(c, (body ?: "").toByteArray())
        errorOf(ctx, a, c)
    }

    /** Streams a file to the TV (/api/upload). [progress] gets 0..100. Returns the error text or null. */
    fun upload(ctx: Context, name: String, size: Long, open: Boolean, data: InputStream, progress: (Int) -> Unit): String? = withTv(ctx) { a ->
        val c = connect(a, "/api/upload?name=${Uri.encode(name)}&open=${if (open) 1 else 0}", 60_000)
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/octet-stream")
        c.setFixedLengthStreamingMode(size)   // the TV needs Content-Length
        c.outputStream.use { out ->
            val buf = ByteArray(64 * 1024)
            var sent = 0L
            var last = -1
            while (true) {
                val n = data.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                sent += n
                val p = if (size > 0) (sent * 100 / size).toInt() else 0
                if (p != last) { last = p; progress(p) }
            }
        }
        errorOf(ctx, a, c)
    }

    /** Gets a file; [save] reads it and knows its size (-1: unknown). Returns the error text or null. */
    fun download(ctx: Context, path: String, save: (InputStream, Long) -> Unit): String? = withTv(ctx) { a ->
        val c = connect(a, path, 60_000)
        try {
            if (c.responseCode == 200) { c.inputStream.use { save(it, c.contentLengthLong) }; null } else errorOf(ctx, a, c)
        } finally { c.disconnect() }
    }

    /**
     * Asks the TV to show this phone's screen. [start] gets the open connection for the packets (see Cast.kt on
     * the TV). Returns the error text or null.
     */
    fun cast(ctx: Context, start: (Socket) -> Unit): String? = withTv(ctx) { a ->
        val raw = Socket()
        var ok = false
        try {
            raw.connect(InetSocketAddress(a.link.host, a.link.port), 5000)
            raw.tcpNoDelay = true
            raw.sendBufferSize = 512 * 1024
            raw.soTimeout = 8000
            val s = a.link.pin.sockets.createSocket(raw, a.link.host, a.link.port, true) as SSLSocket
            s.soTimeout = 8000
            s.startHandshake()   // checks the certificate
            s.outputStream.write("POST /api/cast HTTP/1.1\r\nHost: ${a.link.host}:${a.link.port}\r\nX-Key: ${a.token}\r\nContent-Length: 0\r\n\r\n".toByteArray())
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val b = s.inputStream.read()
                if (b < 0 || head.length > 8192) throw IOException("No answer")
                head.append(b.toChar())
            }
            if (head.startsWith("HTTP/1.1 200")) { ok = true; start(s); null }
            else if (head.startsWith("HTTP/1.1 401")) removed(ctx, a)
            else "The TV can't show the screen now"
        } finally { if (!ok) raw.close() }
    }

    // ------------------------------------------------------------------ HTTP

    private fun open(url: String, link: TvLink?, connectMs: Int, readMs: Int) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = connectMs
        readTimeout = readMs
        instanceFollowRedirects = false   // the token must not follow a redirect to somewhere else
        if (link != null) (this as HttpsURLConnection).run {
            sslSocketFactory = link.pin.sockets
            hostnameVerifier = link.pin.anyName
        }
    }

    private fun send(c: HttpURLConnection, bytes: ByteArray) {
        c.doOutput = true
        c.setFixedLengthStreamingMode(bytes.size)
        c.outputStream.use { it.write(bytes) }
    }

    /** Answers are short. Reading them to the end keeps the connection open for the next key. */
    private fun text(i: InputStream): String = i.use { s ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > 256 * 1024) throw IOException("Answer too long")
        }
        out.toString("UTF-8")
    }

    private fun errorOf(ctx: Context, a: Access, c: HttpURLConnection): String? = when (c.responseCode) {
        200 -> { text(c.inputStream); null }
        401 -> removed(ctx, a)
        else -> errorText(c)
    }

    private fun removed(ctx: Context, a: Access): String {
        TvStore.rejected(ctx, a.tv.host, a.token)
        return "This phone was removed on the TV. Open Orbit Remote to pair again"
    }

    private fun errorText(c: HttpURLConnection): String {
        val msg = try { JSONObject(text(c.errorStream ?: c.inputStream)).optString("error") } catch (_: Exception) { "" }
        return msg.ifEmpty { "TV error ${c.responseCode}" }
    }

    /** The phone's own IPv4 address on the current Wi-Fi/LAN, for scanning the network. */
    fun phoneIp(ctx: Context): String? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val net = cm.activeNetwork ?: return null
        val lp = cm.getLinkProperties(net) ?: return null
        return lp.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }?.hostAddress
    }

    private val CERT = Regex("[0-9a-f]{64}")
}
