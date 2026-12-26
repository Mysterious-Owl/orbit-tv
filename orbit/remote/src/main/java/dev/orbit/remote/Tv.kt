package dev.orbit.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import dev.orbit.remote.TvProof.toHex
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URL
import java.security.SecureRandom

/** A TV running Orbit, found on the Wi-Fi. */
data class TvAddress(val name: String, val host: String, val port: Int = 8080) {
    val base get() = "http://$host:$port"
}

/**
 * The TV this phone is paired with. Pairing gives the phone its own token and an id for it; both are
 * kept per address, so switching back to another TV needs no code.
 */
object TvStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("tv", Context.MODE_PRIVATE)

    fun current(ctx: Context): TvAddress? {
        val p = sp(ctx)
        val host = p.getString("host", null) ?: return null
        return TvAddress(p.getString("name", "TV")!!, host, p.getInt("port", 8080))
    }

    fun token(ctx: Context, host: String): String? = sp(ctx).getString("token@$host", null)
    fun id(ctx: Context, host: String): String? = sp(ctx).getString("id@$host", null)

    /** The ids this phone has on all its TVs. They only tell a TV which proof to send. */
    fun ids(ctx: Context): String = sp(ctx).all.filterKeys { it.startsWith("id@") }.values.joinToString(",")

    /** True after an update from the version that used the 6-digit PIN for everything. */
    fun fromPinTimes(ctx: Context) = sp(ctx).contains("pin")

    fun select(ctx: Context, tv: TvAddress) {
        sp(ctx).edit().putString("host", tv.host).putInt("port", tv.port).putString("name", tv.name).apply()
    }

    fun save(ctx: Context, tv: TvAddress, id: String, token: String) {
        val e = sp(ctx).edit()
        sp(ctx).all.keys.filter { it == "pin" || it.startsWith("pin@") || it.startsWith("key@") }.forEach { e.remove(it) }
        e.putString("id@${tv.host}", id).putString("token@${tv.host}", token).apply()
        select(ctx, tv)
    }

    /** Unpair: drops the TV and everything remembered about it. */
    fun forget(ctx: Context) {
        val host = sp(ctx).getString("host", null)
        sp(ctx).edit().remove("host").remove("token@$host").remove("id@$host").remove("pin").remove("pin@$host").remove("key@$host").apply()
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
            .remove("id@$old").remove("token@$old").apply()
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
    OK,         // proved that it is the TV this phone is paired with: the token may be sent
    SILENT,     // nothing answers
    TOO_OLD,    // Orbit from before every phone had its own token
    STRANGER,   // an Orbit TV, but not paired with this phone (any more), or another device
}

/** Blocking HTTP calls to the TV. Call from a background thread. */
object TvApi {
    private class Ping(val name: String, val ip: String, val auth: Int, val id: String, val proof: String, val nonce: String)

    /** Asks who is there. Sends nothing secret. */
    private fun ping(ctx: Context, host: String, port: Int, timeoutMs: Int): Ping? = try {
        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }.toHex()
        val ip = InetAddress.getByName(host).hostAddress ?: host   // the TV signs the address, not a name for it
        val c = open("http://$ip:$port/api/ping?n=$nonce&i=${TvStore.ids(ctx)}", timeoutMs, timeoutMs * 2)
        try {
            if (c.responseCode != 200) null
            else JSONObject(c.inputStream.bufferedReader().readText()).takeIf { it.optBoolean("ok") }?.let { j ->
                Ping(j.optString("name").ifEmpty { "Orbit TV" }, ip, j.optInt("auth"), j.optString("id"), j.optString("proof"), nonce)
            }
        } finally { c.disconnect() }
    } catch (_: Exception) { null }

    private fun proved(ctx: Context, p: Ping): Boolean {
        val token = TvStore.tokenOfId(ctx, p.id) ?: return false
        return TvProof.matches(token, p.nonce, p.ip, p.proof)
    }

    /** The Orbit TV at this address, or null. A paired TV is recognised even after its address changed. */
    fun find(ctx: Context, host: String, port: Int = 8080, timeoutMs: Int = 600): TvAddress? {
        val p = ping(ctx, host, port, timeoutMs) ?: return null
        return TvAddress(p.name, p.ip, port).also { if (proved(ctx, p)) TvStore.moved(ctx, it, p.id) }
    }

    // The last TV that proved itself: "address on network", and until when that is good enough.
    @Volatile private var checked = ""
    @Volatile private var checkedUntil = 0L

    /** Makes the TV prove who it is. The answer counts for [CHECK_MS] on the same network, so that held-down keys stay quick. */
    fun check(ctx: Context, tv: TvAddress, fresh: Boolean = false): TvState {
        val net = ctx.getSystemService(ConnectivityManager::class.java)?.activeNetwork
        val key = "${tv.host}:${tv.port} ${TvStore.id(ctx, tv.host)} $net"
        if (!fresh && key == checked && SystemClock.elapsedRealtime() < checkedUntil) return TvState.OK
        checked = ""
        val p = ping(ctx, tv.host, tv.port, 3000) ?: return TvState.SILENT
        if (p.auth < 2) return TvState.TOO_OLD
        if (p.id != TvStore.id(ctx, tv.host) || !proved(ctx, p)) return TvState.STRANGER
        checkedUntil = SystemClock.elapsedRealtime() + CHECK_MS
        checked = key
        return TvState.OK
    }

    /** The token for the paired TV once it has proved itself, or the reason why not. */
    class Access(val token: String?, val error: String)

    fun access(ctx: Context, tv: TvAddress): Access {
        val token = TvStore.token(ctx, tv.host) ?: return Access(null, "Open Orbit Remote to pair with ${tv.name} again")
        return when (check(ctx, tv)) {
            TvState.OK -> Access(token, "")
            TvState.SILENT -> Access(null, "TV not reachable (${tv.host})")
            TvState.TOO_OLD -> Access(null, tooOld(tv))
            TvState.STRANGER -> Access(null, "${tv.name} does not know this phone. Open Orbit Remote to pair again")
        }
    }

    fun tooOld(tv: TvAddress) = "Orbit on ${tv.name} is too old for this app. Update Orbit on the TV first."

    /** Pairs with the code on the TV (or the one-time ticket of an "Open in the app" link). Returns the error text or null. */
    fun pair(ctx: Context, tv: TvAddress, secret: String): String? = try {
        val c = open("${tv.base}/api/pair", 3000, 10_000)
        c.requestMethod = "POST"
        c.setRequestProperty("Content-Type", "application/json")
        // Pairing again: the TV replaces the old entry. Only sent to a TV that has just proved itself.
        if (check(ctx, tv, fresh = true) == TvState.OK) c.setRequestProperty("X-Key", TvStore.token(ctx, tv.host))
        send(c, JSONObject().put("code", secret).put("name", deviceName(ctx)).toString().toByteArray())
        try {
            if (c.responseCode == 200) {
                val j = JSONObject(c.inputStream.bufferedReader().readText())
                TvStore.save(ctx, tv, j.getString("id"), j.getString("token"))
                null
            } else errorText(c)
        } finally { c.disconnect() }
    } catch (_: Exception) { "${tv.name} is not answering." }

    private fun deviceName(ctx: Context) =
        (Settings.Global.getString(ctx.contentResolver, "device_name")?.takeIf { it.isNotBlank() } ?: Build.MODEL).take(34) + " (app)"

    /** POST to an API path on the paired TV, e.g. "/api/key?key=volup". Returns the error text or null. */
    fun post(ctx: Context, path: String, body: String? = null): String? {
        val tv = TvStore.current(ctx) ?: return "No TV connected. Open Orbit Remote first."
        val a = access(ctx, tv)
        val token = a.token ?: return a.error
        return try {
            val c = open("${tv.base}$path", 3000, 15_000)
            c.requestMethod = "POST"
            c.setRequestProperty("X-Key", token)
            send(c, (body ?: "").toByteArray())
            try { errorOf(ctx, tv, token, c) } finally { c.disconnect() }
        } catch (e: Exception) {
            checked = ""
            "TV not reachable (${tv.host})"
        }
    }

    /** Streams a file to the TV (/api/upload). [progress] gets 0..100. Returns the error text or null. */
    fun upload(ctx: Context, name: String, size: Long, open: Boolean, data: InputStream, progress: (Int) -> Unit): String? {
        val tv = TvStore.current(ctx) ?: return "No TV connected"
        val a = access(ctx, tv)
        val token = a.token ?: return a.error
        return try {
            val c = open("${tv.base}/api/upload?name=${Uri.encode(name)}&open=${if (open) 1 else 0}", 3000, 60_000)
            c.requestMethod = "POST"
            c.setRequestProperty("X-Key", token)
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
            try { errorOf(ctx, tv, token, c) } finally { c.disconnect() }
        } catch (e: Exception) {
            "Sending failed: ${e.message ?: "connection lost"}"
        }
    }

    private fun open(url: String, connectMs: Int, readMs: Int) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = connectMs
        readTimeout = readMs
        instanceFollowRedirects = false   // the token must not follow a redirect to somewhere else
    }

    private fun send(c: HttpURLConnection, bytes: ByteArray) {
        c.doOutput = true
        c.setFixedLengthStreamingMode(bytes.size)
        c.outputStream.use { it.write(bytes) }
    }

    private fun errorOf(ctx: Context, tv: TvAddress, token: String, c: HttpURLConnection): String? {
        val code = c.responseCode
        if (code == 200) return null
        if (code == 401) {
            TvStore.rejected(ctx, tv.host, token)
            return "This phone was removed on the TV. Open Orbit Remote to pair again"
        }
        return errorText(c)
    }

    private fun errorText(c: HttpURLConnection): String {
        val text = try { (c.errorStream ?: c.inputStream).bufferedReader().readText() } catch (_: Exception) { "" }
        val msg = try { JSONObject(text).optString("error") } catch (_: Exception) { "" }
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

    private const val CHECK_MS = 30_000L
}
