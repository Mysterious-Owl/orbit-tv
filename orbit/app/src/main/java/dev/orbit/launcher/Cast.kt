package dev.orbit.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Screen sharing receiver: a phone (Orbit Remote app) sends its screen as H.264 video, plus
 * raw PCM sound, over one TCP connection on port [PORT]. [CastActivity] shows it full screen.
 *
 * Protocol (big-endian):
 *   phone -> TV  "ORBITCAST 2 <token> <device name>\n"      TV -> phone  "OK\n" or "ERR <reason>\n"
 *   (the token is the one the phone got when it paired, see [PhoneAuth])
 *   then packets: type (1 byte), length (4 bytes), payload
 *     1 size   : int width, int height
 *     2 config : H.264 codec config (SPS/PPS)
 *     3 video  : long ptsUs, byte flags (1 = key frame), H.264 data
 *     4 audio  : PCM 16-bit stereo 48 kHz (old phones' app)
 *     5 bye
 *     6 audio config : AAC-LC 48 kHz stereo codec config (csd-0)
 *     7 audio  : one AAC frame
 */
object Cast {
    const val PORT = 8081
    private const val TAG = "OrbitCast"

    @Volatile var pending: Socket? = null
    @Volatile var pendingName = ""
    @Volatile private var current: Socket? = null
    private var server: ServerSocket? = null
    /** Phones that have not shown their token yet: 5 s, and only a few at a time. */
    private val lobby = Lobby<Socket>(8, 3, 5000, SystemClock::elapsedRealtime) { try { it.close() } catch (_: Exception) {} }

    fun start(ctx: Context) {
        if (server != null) return
        val app = ctx.applicationContext
        Thread({
            try {
                val ss = ServerSocket(PORT)
                ss.soTimeout = 1000   // to look for connections that took too long
                server = ss
                while (!ss.isClosed) {
                    val s = try { ss.accept() } catch (_: SocketTimeoutException) { lobby.expire(); continue }
                    if (!lobby.enter(s, s.inetAddress?.hostAddress.orEmpty())) { s.close(); continue }
                    Thread({ handshake(app, s) }, "cast-hello").start()
                }
            } catch (e: Exception) {
                if (server != null) Log.w(TAG, "Cast server stopped", e)
            }
        }, "cast-server").start()
    }

    fun stop() {
        val ss = server; server = null
        try { ss?.close() } catch (_: Exception) {}
        end()
    }

    /** Closes the running share (TV Back button, or a new phone takes over). */
    fun end() {
        try { current?.close() } catch (_: Exception) {}
        current = null
    }

    private fun handshake(ctx: Context, s: Socket) {
        try {
            s.soTimeout = 5000
            s.tcpNoDelay = true
            val line = readLine(s) ?: return s.close()
            val parts = line.split(' ', limit = 4)
            val out = s.getOutputStream()
            when {
                parts.size < 3 || parts[0] != "ORBITCAST" -> { s.close(); return }
                parts[1] == "1" -> { out.write("ERR ${RemoteServer.OLD_PHONE}\n".toByteArray()); s.close(); return }
                Phones.auth(ctx).find(parts[2]) == null -> {
                    out.write("ERR This phone is not paired with the TV. Open Orbit Remote to pair it.\n".toByteArray()); s.close(); return
                }
            }
            lobby.leave(s)
            out.write("OK\n".toByteArray()); out.flush()
            s.soTimeout = 20_000            // the phone sends at least ~10 frames a second; silence = gone
            end()                            // one share at a time: the newest wins
            current = s
            pending = s
            pendingName = parts.getOrNull(3).orEmpty().ifBlank { "Phone" }
            ctx.startActivity(Intent(ctx, CastActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (e: Exception) {
            Log.w(TAG, "Handshake failed", e)
            try { s.close() } catch (_: Exception) {}
        } finally {
            lobby.leave(s)
        }
    }

    private fun readLine(s: Socket): String? {
        val sb = StringBuilder()
        val input = s.getInputStream()
        while (sb.length < 300) {
            val c = input.read()
            if (c < 0) return null
            if (c == '\n'.code) return sb.toString().trim()
            sb.append(c.toChar())
        }
        return null
    }
}

/** Full-screen view of a phone's shared screen. Back on the TV remote stops it. */
class CastActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var root: FrameLayout
    private lateinit var view: SurfaceView
    private lateinit var label: TextView
    @Volatile private var surface: Surface? = null
    @Volatile private var running = false
    private var reader: Thread? = null
    private var socket: Socket? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        view = SurfaceView(this)
        root.addView(view, FrameLayout.LayoutParams(1, 1, Gravity.CENTER))
        label = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 22f; gravity = Gravity.CENTER
            text = "Waiting for ${Cast.pendingName}..."
        }
        root.addView(label, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        view.holder.addCallback(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A new share replaced the old one: restart the reader on the same surface.
        stopReader()
        if (surface != null) startReader()
    }

    override fun surfaceCreated(h: SurfaceHolder) { surface = h.surface; startReader() }
    override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {}
    override fun surfaceDestroyed(h: SurfaceHolder) { stopReader(); surface = null }

    private fun startReader() {
        val s = Cast.pending ?: return
        Cast.pending = null
        socket = s
        running = true
        val name = Cast.pendingName
        reader = Thread({ read(s, name) }, "cast-read").also { it.start() }
    }

    private fun stopReader() {
        running = false
        try { socket?.close() } catch (_: Exception) {}
        reader?.join(1500)
        reader = null
    }

    /** Fits the picture to the TV screen, keeping its shape (a portrait phone gets black bars). */
    private fun fit(w: Int, h: Int) = runOnUiThread {
        val sw = root.width.coerceAtLeast(1); val sh = root.height.coerceAtLeast(1)
        val scale = minOf(sw.toFloat() / w, sh.toFloat() / h)
        view.layoutParams = FrameLayout.LayoutParams((w * scale).toInt(), (h * scale).toInt(), Gravity.CENTER)
        label.text = ""
    }

    private fun read(s: Socket, name: String) {
        var codec: MediaCodec? = null
        var audio: AudioTrack? = null
        var width = 0; var height = 0
        val info = MediaCodec.BufferInfo()
        var ended = "Screen sharing ended"
        try {
            val input = DataInputStream(BufferedInputStream(s.getInputStream(), 512 * 1024))
            while (running) {
                val type = input.readUnsignedByte()
                val len = input.readInt()
                if (len < 0 || len > 16 * 1024 * 1024) throw IllegalStateException("bad packet")
                when (type) {
                    1 -> { width = input.readInt(); height = input.readInt() }
                    2 -> {
                        val csd = ByteArray(len).also { input.readFully(it) }
                        drain?.let { it.stop(); drain = null }
                        codec?.let { try { it.stop(); it.release() } catch (_: Exception) {} }
                        val c = MediaCodec.createDecoderByType("video/avc")
                        val fmt = MediaFormat.createVideoFormat("video/avc", width, height)
                        c.configure(fmt, surface ?: throw EOFException(), null, 0)
                        c.start()
                        queue(c, csd, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
                        codec = c
                        drain = Drain(c)
                        fit(width, height)
                    }
                    3 -> {
                        val pts = input.readLong()
                        val flags = input.readUnsignedByte()
                        val data = ByteArray(len - 9).also { input.readFully(it) }
                        val c = codec ?: continue
                        queue(c, data, pts, if (flags and 1 != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    }
                    4 -> {
                        val pcm = ByteArray(len).also { input.readFully(it) }
                        val a = audio ?: newAudio().also { audio = it }
                        play(a, pcm, pcm.size)
                    }
                    5 -> { ended = "$name stopped sharing"; break }
                    6 -> {
                        val csd = ByteArray(len).also { input.readFully(it) }
                        aac?.let { try { it.stop(); it.release() } catch (_: Exception) {} }
                        val f = MediaFormat.createAudioFormat("audio/mp4a-latm", 48_000, 2)
                        f.setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(csd))
                        f.setInteger(MediaFormat.KEY_IS_ADTS, 0)
                        aac = MediaCodec.createDecoderByType("audio/mp4a-latm").also { it.configure(f, null, null, 0); it.start() }
                    }
                    7 -> {
                        val frame = ByteArray(len).also { input.readFully(it) }
                        val d = aac ?: continue
                        val i = d.dequeueInputBuffer(20_000)
                        if (i >= 0) {
                            val b = d.getInputBuffer(i)!!
                            b.clear()
                            if (frame.size <= b.capacity()) { b.put(frame); d.queueInputBuffer(i, 0, frame.size, 0, 0) }
                            else d.queueInputBuffer(i, 0, 0, 0, 0)
                        }
                        while (true) {
                            val o = d.dequeueOutputBuffer(ainfo, 0)
                            if (o < 0) { if (o == MediaCodec.INFO_TRY_AGAIN_LATER) break else continue }
                            val ob = d.getOutputBuffer(o)
                            if (ob != null && ainfo.size > 0) {
                                if (pcmBuf.size < ainfo.size) pcmBuf = ByteArray(ainfo.size)
                                ob.position(ainfo.offset); ob.get(pcmBuf, 0, ainfo.size)
                                val a = audio ?: newAudio().also { audio = it }
                                play(a, pcmBuf, ainfo.size)
                            }
                            d.releaseOutputBuffer(o, false)
                        }
                    }
                    else -> input.skipBytes(len)
                }
            }
        } catch (e: Exception) {
            if (running) Log.i("OrbitCast", "Share ended: $e")
        } finally {
            drain?.stop(); drain = null
            try { codec?.stop(); codec?.release() } catch (_: Exception) {}
            try { aac?.stop(); aac?.release() } catch (_: Exception) {}
            aac = null; buffered = 0
            try { audio?.stop(); audio?.release() } catch (_: Exception) {}
            try { s.close() } catch (_: Exception) {}
            if (running) runOnUiThread {
                Toast.makeText(this, ended, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    @Volatile private var drain: Drain? = null

    /** Shows decoded pictures as soon as they are ready, on its own thread, so reading never waits on the screen. */
    private class Drain(private val c: MediaCodec) {
        @Volatile private var on = true
        private val t = Thread({
            val info = MediaCodec.BufferInfo()
            try {
                while (on) {
                    val out = c.dequeueOutputBuffer(info, 50_000)
                    if (out >= 0) c.releaseOutputBuffer(out, System.nanoTime())   // show now, not at the phone's clock
                }
            } catch (_: Exception) {}
        }, "cast-draw").also { it.start() }
        fun stop() { on = false; t.join(500) }
    }

    private fun queue(c: MediaCodec, data: ByteArray, pts: Long, flags: Int) {
        val i = c.dequeueInputBuffer(200_000)
        if (i < 0) return                       // decoder busy: skip this frame
        val buf = c.getInputBuffer(i) ?: return
        buf.clear()
        if (data.size > buf.capacity()) { c.queueInputBuffer(i, 0, 0, pts, 0); return }
        buf.put(data)
        c.queueInputBuffer(i, 0, data.size, pts, flags)
    }

    private var aac: MediaCodec? = null
    private val ainfo = MediaCodec.BufferInfo()
    private var pcmBuf = ByteArray(8192)
    private var buffered = 0

    /** Never waits for the speaker (late sound is dropped, the picture never stalls); starts after ~100 ms of cushion. */
    private fun play(a: AudioTrack, pcm: ByteArray, n: Int) {
        a.write(pcm, 0, n, AudioTrack.WRITE_NON_BLOCKING)
        if (a.playState != AudioTrack.PLAYSTATE_PLAYING) {
            buffered += n
            if (buffered >= 48_000 * 4 / 10) a.play()
        }
    }

    private fun newAudio(): AudioTrack {
        val rate = 48_000
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(min * 2, rate * 4 * 2 / 5))   // ~400 ms
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP) { finish(); return true }
        return super.dispatchKeyEvent(e)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        stopReader()
        super.onDestroy()
    }
}
