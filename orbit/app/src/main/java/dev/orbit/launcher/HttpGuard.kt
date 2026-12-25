package dev.orbit.launcher

import java.io.IOException
import java.io.InputStream

/** First part of an HTTP request, with limits so that a stranger can't fill the TV's memory. No Android code. */
class HttpHead(val method: String, val target: String, val headers: Map<String, String>) {
    companion object {
        const val MAX_LINE = 8 * 1024
        const val MAX_HEADERS = 50
        const val MAX_TOTAL = 16 * 1024

        /** Null when the connection closed or sent no HTTP; throws when it is over a limit. */
        fun read(input: InputStream): HttpHead? {
            var total = 0
            fun line(): String? {
                val sb = StringBuilder()
                while (true) {
                    val c = input.read()
                    if (c == -1) return null
                    if (++total > MAX_TOTAL) throw IOException("Request head too large")
                    if (c == '\n'.code) return sb.toString().trimEnd('\r')
                    if (sb.length >= MAX_LINE) throw IOException("Request line too long")
                    sb.append(c.toChar())
                }
            }
            val first = (line() ?: return null).split(' ')
            if (first.size < 2) return null
            val headers = HashMap<String, String>()
            var count = 0
            while (true) {
                val l = line() ?: return null
                if (l.isEmpty()) return HttpHead(first[0].uppercase(), first[1], headers)
                if (++count > MAX_HEADERS) throw IOException("Too many headers")
                val i = l.indexOf(':')
                if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
            }
        }
    }
}

/**
 * Connections that have not shown a valid token yet. They get [maxMs] in total, one address can hold
 * only [perAddress] of them, and when all [max] places are taken the oldest is closed for the newest.
 * So idle connections can't keep paired phones out. No Android code.
 */
class Lobby<T : Any>(
    private val max: Int,
    private val perAddress: Int,
    private val maxMs: Long,
    private val now: () -> Long,
    private val close: (T) -> Unit,
) {
    private class Guest(val address: String, val since: Long)
    private val guests = LinkedHashMap<T, Guest>()   // oldest first

    /** False: this address already holds enough, turn it away. */
    fun enter(c: T, address: String): Boolean {
        expire()
        val out = synchronized(guests) {
            if (guests.values.count { it.address == address } >= perAddress) return false
            val oldest = if (guests.size >= max) guests.keys.first().also { guests.remove(it) } else null
            guests[c] = Guest(address, now())
            oldest
        }
        out?.let(close)
        return true
    }

    fun leave(c: T) { synchronized(guests) { guests.remove(c) } }

    /** Closes the ones that took too long. Call about once a second. */
    fun expire() {
        val t = now()
        val late = synchronized(guests) {
            guests.filterValues { t - it.since >= maxMs }.keys.toList().onEach { guests.remove(it) }
        }
        late.forEach(close)
    }

    val size get() = synchronized(guests) { guests.size }
}
