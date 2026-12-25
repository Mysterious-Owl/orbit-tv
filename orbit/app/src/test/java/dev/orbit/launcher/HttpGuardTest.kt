package dev.orbit.launcher

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.InputStream

class HttpGuardTest {
    private fun read(s: String) = HttpHead.read(s.byteInputStream())
    private fun fails(s: String) = assertThrows(IOException::class.java) { read(s) }

    @Test fun readsAHead() {
        val h = read("post /api/key?key=ok HTTP/1.1\r\nX-Key: abc\r\nHost:tv\r\n\r\nbody")!!
        assertEquals("POST", h.method); assertEquals("/api/key?key=ok", h.target)
        assertEquals(mapOf("x-key" to "abc", "host" to "tv"), h.headers)
    }

    @Test fun nothingUseful() {
        assertNull(read("")); assertNull(read("hello\r\n\r\n")); assertNull(read("GET / HTTP/1.1\r\nHost: tv\r\n"))
    }

    @Test fun limits() {
        fun head(n: Int, value: String = "v") = "GET / HTTP/1.1\r\n" + (1..n).joinToString("") { "h$it: $value\r\n" } + "\r\n"
        assertEquals(HttpHead.MAX_HEADERS, read(head(HttpHead.MAX_HEADERS))!!.headers.size)
        fails(head(HttpHead.MAX_HEADERS + 1))
        fails(head(40, "x".repeat(1000)))                         // small lines, too much together
        fails("GET /" + "a".repeat(HttpHead.MAX_LINE) + " HTTP/1.1\r\n\r\n")
        var given = 0                                             // a stream that never ends
        val endless = object : InputStream() { override fun read(): Int { given++; return 'a'.code } }
        assertThrows(IOException::class.java) { HttpHead.read(endless) }
        assertTrue(given <= HttpHead.MAX_LINE + 1)
    }

    private var t = 0L
    private val closed = mutableListOf<String>()
    private fun lobby() = Lobby<String>(4, 2, 1000, { t }) { closed += it }

    @Test fun oneAddressCannotTakeAllPlaces() {
        val l = lobby()
        assertTrue(l.enter("a1", "a")); assertTrue(l.enter("a2", "a")); assertFalse(l.enter("a3", "a"))
        assertTrue(l.enter("b1", "b"))
        l.leave("a1"); assertTrue(l.enter("a4", "a"))
        assertTrue(closed.isEmpty())
    }

    @Test fun whenFullTheOldestMakesRoom() {
        val l = lobby(); for (x in listOf("a", "b", "c", "d")) l.enter(x, x)
        assertTrue(l.enter("e", "e")); assertEquals(listOf("a"), closed); assertEquals(4, l.size)
    }

    @Test fun slowOnesAreClosedPairedOnesNot() {
        val l = lobby(); l.enter("slow", "a"); l.enter("paired", "a"); l.leave("paired")
        t = 999; l.expire(); assertTrue(closed.isEmpty())
        t = 1000; l.expire(); assertEquals(listOf("slow"), closed); assertEquals(0, l.size)
    }

    @Test fun tickets() {
        val k = Tickets({ t }, 100); val a = k.issue("a"); val b = k.issue("b")
        assertEquals("a", k.get(a)); assertEquals("a", k.take(a)); assertNull(k.get(a)); assertEquals("b", k.get(b)); assertNull(k.get("x"))
        t += 100; assertNull(k.get(b))
    }
}
