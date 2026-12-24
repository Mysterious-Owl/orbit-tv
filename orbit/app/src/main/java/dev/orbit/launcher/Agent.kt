package dev.orbit.launcher

import android.content.Context
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * Orbit Agent: Orbit talks to the TV's own ADB service (127.0.0.1:5555), the
 * same way a computer does. That gives it what a normal app is not allowed to do
 * on Android 9: real key presses and taps in every app, closing apps, freeing
 * RAM, listing running apps and taking screenshots.
 *
 * The first connection shows "Allow USB debugging?" on the TV once; tick
 * "Always allow from this computer". Wireless ADB must stay on.
 *
 * Only fixed commands built inside Orbit are run; the phone remote can never
 * send its own shell commands.
 */
object Agent {
    private const val TAG = "OrbitAgent"
    private const val PORT = 5555

    private const val A_CNXN = 0x4e584e43
    private const val A_AUTH = 0x48545541
    private const val A_OPEN = 0x4e45504f
    private const val A_OKAY = 0x59414b4f
    private const val A_CLSE = 0x45534c43
    private const val A_WRTE = 0x45545257
    private const val VERSION = 0x01000000
    private const val MAX_DATA = 256 * 1024

    private const val AUTH_TOKEN = 1
    private const val AUTH_SIGNATURE = 2
    private const val AUTH_RSAPUBLICKEY = 3

    /** "connected", "waiting" (popup shown on the TV), "off" (wireless ADB off) or "error". */
    @Volatile var state = "off"
        private set
    @Volatile var lastError: String? = null
        private set

    private val lock = Any()
    private var sock: Socket? = null
    private var input: DataInputStream? = null
    private var output: OutputStream? = null
    private var nextLocalId = 1
    private lateinit var appCtx: Context

    val connected get() = state == "connected"

    // ------------------------------------------------------------------ public

    /** Runs a shell command and returns its output, or null when the agent is not available. */
    fun shell(ctx: Context, cmd: String, timeoutMs: Int = 15_000): String? =
        shellBytes(ctx, cmd, timeoutMs)?.toString(Charsets.UTF_8)

    fun shellBytes(ctx: Context, cmd: String, timeoutMs: Int = 15_000): ByteArray? {
        if (connecting) return null   // waiting for the user to accept the popup
        return synchronized(lock) { shellLocked(ctx, cmd, timeoutMs) }
    }

    @Volatile private var connecting = false

    /**
     * Runs [cmd] with [data] as its input, over a raw stream (no terminal, so bytes arrive unchanged).
     * The command must end by itself once it has read the data (e.g. `head -c N`). Returns its output, or null.
     */
    fun pipe(ctx: Context, cmd: String, data: ByteArray, timeoutMs: Int = 3000): String? {
        if (connecting) return null
        return synchronized(lock) {
            appCtx = ctx.applicationContext
            try {
                if (sock == null) { shellLocked(ctx, "true", 3000) ?: return@synchronized null }
                runStream("exec:$cmd", timeoutMs, data).toString(Charsets.UTF_8)
            } catch (e: Exception) {
                Log.w(TAG, "Pipe failed ($cmd): ${e.message}")
                lastError = e.message
                close(); null
            }
        }
    }

    private fun shellLocked(ctx: Context, cmd: String, timeoutMs: Int): ByteArray? {
        appCtx = ctx.applicationContext
        for (attempt in 0..1) {
            try {
                if (sock == null) {
                    // Do not pop up "Allow USB debugging" on every request: retry at most every 20 s.
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (state != "connected" && now - lastAttempt < 20_000 && lastAttempt != 0L) return null
                    lastAttempt = now
                    connect(waitForUser = false)
                }
                if (sock == null) return null
                return runStream("shell:$cmd", timeoutMs)
            } catch (e: Exception) {
                Log.w(TAG, "Command failed ($cmd): ${e.message}")
                lastError = e.message
                close()
            }
        }
        return null
    }

    private var lastAttempt = 0L

    /**
     * Connects in the background, waiting up to [waitMs] for the user to accept the
     * "Allow USB debugging?" popup. Used by Settings and at boot.
     */
    fun connectAsync(ctx: Context, waitMs: Int = 60_000, done: ((Boolean) -> Unit)? = null) {
        appCtx = ctx.applicationContext
        if (connecting) return
        connecting = true
        Thread {
            val ok = synchronized(lock) {
                try {
                    if (sock == null) connect(waitForUser = true, waitMs = waitMs)
                    sock != null
                } catch (e: Exception) {
                    lastError = e.message
                    close(); false
                }
            }
            connecting = false
            done?.invoke(ok)
        }.apply { isDaemon = true; name = "agent-connect" }.start()
    }

    // ------------------------------------------------------------------ protocol

    private fun connect(waitForUser: Boolean, waitMs: Int = 60_000) {
        val s = Socket()
        try {
            s.connect(InetSocketAddress("127.0.0.1", PORT), 2000)
        } catch (e: IOException) {
            state = "off"
            lastError = "Wireless ADB is off"
            s.close()
            return
        }
        s.soTimeout = 10_000
        s.tcpNoDelay = true
        sock = s
        input = DataInputStream(s.getInputStream().buffered())
        output = s.getOutputStream()

        send(A_CNXN, VERSION, MAX_DATA, "host::orbit\u0000".toByteArray())
        val keys = keyPair()
        var sentSignature = false
        while (true) {
            val m = read()
            when (m.cmd) {
                A_CNXN -> { state = "connected"; lastError = null; Log.i(TAG, "Connected"); return }
                A_AUTH -> {
                    if (m.arg0 != AUTH_TOKEN) throw IOException("Unexpected auth message")
                    if (!sentSignature) {
                        sentSignature = true
                        send(A_AUTH, AUTH_SIGNATURE, 0, sign(keys, m.data))
                    } else {
                        // Our key is not trusted yet: offer it, which shows the popup on the TV.
                        if (!waitForUser) {
                            state = "waiting"
                            lastError = "Waiting for \"Allow USB debugging\" on the TV"
                        }
                        send(A_AUTH, AUTH_RSAPUBLICKEY, 0, publicKeyBlob(keys))
                        state = "waiting"
                        s.soTimeout = if (waitForUser) waitMs else 2_000
                        try {
                            val r = read()
                            if (r.cmd == A_CNXN) { state = "connected"; lastError = null; s.soTimeout = 10_000; return }
                            throw IOException("Not allowed")
                        } catch (e: java.net.SocketTimeoutException) {
                            lastError = "Allow USB debugging on the TV (tick \"Always allow\")"
                            close(keepState = true)
                            return
                        }
                    }
                }
                else -> {}
            }
        }
    }

    private class Msg(val cmd: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    private fun send(cmd: Int, a0: Int, a1: Int, data: ByteArray = ByteArray(0)) {
        val b = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        var sum = 0
        for (x in data) sum += (x.toInt() and 0xff)
        b.putInt(cmd).putInt(a0).putInt(a1).putInt(data.size).putInt(sum).putInt(cmd.inv())
        b.put(data)
        output!!.write(b.array())
        output!!.flush()
    }

    private fun read(): Msg {
        val h = ByteArray(24)
        input!!.readFully(h)
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.int; val a0 = b.int; val a1 = b.int; val len = b.int
        if (len < 0 || len > MAX_DATA * 2) throw IOException("Bad packet")
        val data = ByteArray(len)
        input!!.readFully(data)
        return Msg(cmd, a0, a1, data)
    }

    private fun runStream(service: String, timeoutMs: Int, stdin: ByteArray? = null): ByteArray {
        val local = nextLocalId++
        sock!!.soTimeout = timeoutMs
        send(A_OPEN, local, 0, (service + "\u0000").toByteArray())
        val out = ByteArrayOutputStream()
        var remote = 0
        var pending = stdin
        while (true) {
            val m = read()
            if (m.arg1 != local) continue   // packet for an older stream
            when (m.cmd) {
                A_OKAY -> {
                    remote = m.arg0
                    // The first OKAY opens the stream: now send the input, once.
                    pending?.let { send(A_WRTE, local, remote, it); pending = null }
                }
                A_WRTE -> {
                    out.write(m.data)
                    send(A_OKAY, local, m.arg0)
                    if (out.size() > 32 * 1024 * 1024) throw IOException("Output too large")
                }
                A_CLSE -> {
                    if (remote != 0) send(A_CLSE, local, remote)
                    return out.toByteArray()
                }
            }
        }
    }

    private fun close(keepState: Boolean = false) {
        try { sock?.close() } catch (_: Exception) {}
        sock = null; input = null; output = null
        if (!keepState && state == "connected") state = "error"
    }

    // ------------------------------------------------------------------ keys

    private fun keyPair(): KeyPair {
        val dir = File(appCtx.filesDir, "agent").apply { mkdirs() }
        val priv = File(dir, "key.pk8")
        val pub = File(dir, "key.pub.der")
        val kf = KeyFactory.getInstance("RSA")
        if (priv.exists() && pub.exists()) {
            try {
                return KeyPair(
                    kf.generatePublic(X509EncodedKeySpec(pub.readBytes())),
                    kf.generatePrivate(PKCS8EncodedKeySpec(priv.readBytes())),
                )
            } catch (_: Exception) {}
        }
        val g = KeyPairGenerator.getInstance("RSA")
        g.initialize(2048)
        val kp = g.generateKeyPair()
        priv.writeBytes(kp.private.encoded)
        pub.writeBytes(kp.public.encoded)
        return kp
    }

    /** ADB signs the 20-byte token as if it were a SHA-1 digest. */
    private fun sign(kp: KeyPair, token: ByteArray): ByteArray {
        val prefix = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        )
        val s = Signature.getInstance("NONEwithRSA")
        s.initSign(kp.private)
        s.update(prefix + token)
        return s.sign()
    }

    /** Public key in ADB's own format (Android "mincrypt" RSAPublicKey, base64) + name. */
    private fun publicKeyBlob(kp: KeyPair): ByteArray {
        val pub = kp.public as RSAPublicKey
        val words = 64
        val n = pub.modulus
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = n.mod(r32).modInverse(r32).negate().mod(r32).toInt()
        val rr = BigInteger.ONE.shiftLeft(2048).pow(2).mod(n)
        val b = ByteBuffer.allocate(4 + 4 + words * 4 + words * 4 + 4).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(words).putInt(n0inv)
        var t = n
        repeat(words) { b.putInt(t.mod(r32).toInt()); t = t.shiftRight(32) }
        t = rr
        repeat(words) { b.putInt(t.mod(r32).toInt()); t = t.shiftRight(32) }
        b.putInt(pub.publicExponent.toInt())
        val text = Base64.encodeToString(b.array(), Base64.NO_WRAP) + " orbit@tv\u0000"
        return text.toByteArray()
    }
}
