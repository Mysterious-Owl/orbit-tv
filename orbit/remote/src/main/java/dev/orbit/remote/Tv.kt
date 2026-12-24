package dev.orbit.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL

/** A TV running Orbit, found on the Wi-Fi. */
data class TvAddress(val name: String, val host: String, val port: Int = 8080) {
    val base get() = "http://$host:$port"
}

/** The TV this phone is paired with (address + PIN). */
object TvStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("tv", Context.MODE_PRIVATE)

    fun current(ctx: Context): TvAddress? {
        val p = sp(ctx)
        val host = p.getString("host", null) ?: return null
        return TvAddress(p.getString("name", "TV")!!, host, p.getInt("port", 8080))
    }

    fun pin(ctx: Context): String? = sp(ctx).getString("pin", null)

    /** Remembered PINs per address, so switching back to a TV needs no PIN. */
    fun pinFor(ctx: Context, host: String): String? = sp(ctx).getString("pin@$host", null)

    fun save(ctx: Context, tv: TvAddress, pin: String) {
        sp(ctx).edit()
            .putString("host", tv.host).putInt("port", tv.port).putString("name", tv.name)
            .putString("pin", pin).putString("pin@${tv.host}", pin)
            .apply()
    }

    fun forget(ctx: Context) {
        sp(ctx).edit().remove("host").remove("pin").apply()
    }
}

/** Blocking HTTP calls to the TV. Call from a background thread. */
object TvApi {

    /** Returns the TV's name if an Orbit TV answers at this address. */
    fun ping(host: String, port: Int = 8080, timeoutMs: Int = 600): String? = try {
        val c = URL("http://$host:$port/api/ping").openConnection() as HttpURLConnection
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs * 2
        try {
            if (c.responseCode != 200) null
            else {
                val j = JSONObject(c.inputStream.bufferedReader().readText())
                if (j.optBoolean("ok")) j.optString("name").ifEmpty { "Orbit TV" } else null
            }
        } finally { c.disconnect() }
    } catch (_: Exception) { null }

    /** HTTP status of /api/info with this PIN (200 = right PIN, 401 = wrong, -1 = unreachable). */
    fun checkPin(tv: TvAddress, pin: String): Int = try {
        val c = URL("${tv.base}/api/info?k=${Uri.encode(pin)}").openConnection() as HttpURLConnection
        c.connectTimeout = 3000
        c.readTimeout = 5000
        try { c.responseCode } finally { c.disconnect() }
    } catch (_: Exception) { -1 }

    /** POST to an API path on the paired TV, e.g. "/api/key?key=volup". Returns the error text or null. */
    fun post(ctx: Context, path: String, body: String? = null): String? {
        val tv = TvStore.current(ctx) ?: return "No TV connected. Open Orbit Remote first."
        val pin = TvStore.pin(ctx) ?: return "No TV connected. Open Orbit Remote first."
        val sep = if (path.contains('?')) '&' else '?'
        return try {
            val c = URL("${tv.base}$path${sep}k=${Uri.encode(pin)}").openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.connectTimeout = 3000
            c.readTimeout = 15000
            c.doOutput = true
            val bytes = (body ?: "").toByteArray()
            c.setFixedLengthStreamingMode(bytes.size)
            c.outputStream.use { it.write(bytes) }
            try { errorOf(c) } finally { c.disconnect() }
        } catch (e: Exception) {
            "TV not reachable (${tv.host})"
        }
    }

    /** Streams a file to the TV (/api/upload). [progress] gets 0..100. Returns the error text or null. */
    fun upload(ctx: Context, name: String, size: Long, open: Boolean, data: InputStream, progress: (Int) -> Unit): String? {
        val tv = TvStore.current(ctx) ?: return "No TV connected"
        val pin = TvStore.pin(ctx) ?: return "No TV connected"
        return try {
            val c = URL("${tv.base}/api/upload?name=${Uri.encode(name)}&open=${if (open) 1 else 0}&k=${Uri.encode(pin)}")
                .openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.connectTimeout = 3000
            c.readTimeout = 60_000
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
            try { errorOf(c) } finally { c.disconnect() }
        } catch (e: Exception) {
            "Sending failed: ${e.message ?: "connection lost"}"
        }
    }

    private fun errorOf(c: HttpURLConnection): String? {
        val code = c.responseCode
        if (code == 200) return null
        val text = try { (c.errorStream ?: c.inputStream).bufferedReader().readText() } catch (_: Exception) { "" }
        val msg = try { JSONObject(text).optString("error") } catch (_: Exception) { "" }
        return msg.ifEmpty { if (code == 401) "Wrong PIN: open Orbit Remote and connect again" else "TV error $code" }
    }

    /** The phone's own IPv4 address on the current Wi-Fi/LAN, for scanning the network. */
    fun phoneIp(ctx: Context): String? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val net = cm.activeNetwork ?: return null
        val lp = cm.getLinkProperties(net) ?: return null
        return lp.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }?.hostAddress
    }
}
