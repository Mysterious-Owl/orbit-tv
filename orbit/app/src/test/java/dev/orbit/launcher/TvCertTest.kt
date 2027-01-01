package dev.orbit.launcher

import dev.orbit.shared.Pin
import dev.orbit.shared.Proof
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import javax.net.ssl.SSLException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

class TvCertTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Connects to a server with [cert] and returns what it says. */
    private fun talk(cert: TvCert, pin: Pin): String {
        val server = cert.context().serverSocketFactory.createServerSocket(0, 1, InetAddress.getLoopbackAddress()) as SSLServerSocket
        server.soTimeout = 5000
        val t = thread { try { server.accept().use { it.getOutputStream().write("hello".toByteArray()) } } catch (_: Exception) {} }
        try {
            return (pin.sockets.createSocket(server.inetAddress, server.localPort) as SSLSocket).use {
                it.soTimeout = 5000; it.startHandshake(); it.inputStream.readBytes().decodeToString()
            }
        } finally { server.close(); t.join() }
    }

    @Test fun phoneTalksToItsTvOnly() {
        val mine = TvCert.load(File(tmp.root, "a"))
        val other = TvCert.load(File(tmp.root, "b"))
        assertNotEquals(mine.fingerprint, other.fingerprint)
        assertEquals("hello", talk(mine, Pin(mine.fingerprint)))
        assertThrows(SSLException::class.java) { talk(other, Pin(mine.fingerprint)) }
    }

    @Test fun staysTheSameAfterARestart() {
        val dir = File(tmp.root, "a")
        val first = TvCert.load(dir)
        val again = TvCert.load(dir)
        assertEquals(first.fingerprint, again.fingerprint)
        assertEquals("hello", talk(again, Pin(first.fingerprint)))
        File(dir, "key.pk8").writeBytes(ByteArray(10))           // damaged: a new one, not a crash
        val new = TvCert.load(dir)
        assertEquals("hello", talk(new, Pin(new.fingerprint)))
    }

    @Test fun theTvVouchesForItsCertificate() {
        val key = Proof.key("ab".repeat(32)); val n = "0123456789abcdef"; val cert = "c".repeat(64)
        val right = Proof.signTls(key, n, "192.168.1.50", 8443, cert)
        for (bad in listOf(
            Proof.signTls(key, n, "192.168.1.51", 8443, cert),                    // passed on by another device
            Proof.signTls(key, n, "192.168.1.50", 8443, "d".repeat(64)),          // with its own certificate
            Proof.signTls(key, "0123456789abcdee", "192.168.1.50", 8443, cert),   // an old answer
            Proof.signTls(Proof.key("cd".repeat(32)), n, "192.168.1.50", 8443, cert),
            Proof.sign(key, n, "192.168.1.50"))) assertNotEquals(right, bad)
    }

    @Test fun castPacketsHaveLimits() {
        assertTrue(Cast.fits(1, 8)); assertTrue(Cast.fits(3, 100_000)); assertTrue(Cast.fits(5, 0)); assertTrue(Cast.fits(7, 400))
        for ((t, n) in listOf(1 to 9, 2 to 0, 3 to 9, 3 to -1, 3 to 16_000_000, 4 to 100, 7 to 1_000_000, 9 to 0)) assertFalse(Cast.fits(t, n))
    }
}
