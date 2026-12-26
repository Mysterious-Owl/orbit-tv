package dev.orbit.remote

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Shares this phone's screen (and sound, Android 10+) with the Orbit TV.
 * Screen -> hardware H.264 encoder -> one TCP connection to the TV (port 8081, see Cast.kt on the TV).
 */
class ScreenShareService : Service() {

    companion object {
        private const val TAG = "OrbitShare"
        private const val CHANNEL = "share"
        private const val ID = 11
        private const val PORT = 8081
        private const val MAX_SIZE = 1280            // TV is 1280x720: no point sending more
        @Volatile var state = "off"                  // off / connecting / on
        @Volatile var message = ""

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, ScreenShareService::class.java).setAction("stop"))
        }
    }

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var video: VideoPipe? = null
    private var audioThread: Thread? = null
    private var socket: Socket? = null
    private var out: DataOutputStream? = null
    @Volatile private var active = false
    private var withAudio = false
    private var lastPortrait: Boolean? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("share").also { it.start() }
        handler = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { finish("Stopped"); return START_NOT_STICKY }
        if (active) return START_NOT_STICKY
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data: Intent = intent?.getParcelableExtra("data") ?: run { stopSelf(); return START_NOT_STICKY }
        withAudio = intent.getBooleanExtra("audio", false) && Build.VERSION.SDK_INT >= 29 &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        // Android 14+: the foreground service must run before the screen can be captured.
        val n = notification("Connecting to ${TvStore.current(this)?.name ?: "TV"}...")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else startForeground(ID, n)

        active = true
        state = "connecting"; message = ""
        val mp = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
        if (mp == null) { finish("Screen capture was not allowed"); return START_NOT_STICKY }
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { finish("Sharing stopped") }
        }, handler)
        handler.post { connectAndStart() }
        return START_NOT_STICKY
    }

    private fun connectAndStart() {
        val tv = TvStore.current(this) ?: return finish("No TV connected")
        val access = TvApi.access(this, tv)   // the TV proves who it is first
        val token = access.token ?: return finish(access.error)
        try {
            val s = Socket()
            s.connect(InetSocketAddress(tv.host, PORT), 5000)
            s.tcpNoDelay = true
            s.sendBufferSize = 512 * 1024
            s.getOutputStream().write("ORBITCAST 2 $token ${Build.MODEL.replace('\n', ' ')}\n".toByteArray())
            val reply = StringBuilder()
            val input = s.getInputStream()
            s.soTimeout = 5000
            while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) break; reply.append(c.toChar()) }
            if (reply.toString() != "OK") {
                s.close()
                return finish(reply.removePrefix("ERR ").toString().ifBlank { "The TV did not answer. Update Orbit on the TV." })
            }
            socket = s
            out = DataOutputStream(BufferedOutputStream(s.getOutputStream(), 64 * 1024))
            startSender()
        } catch (e: Exception) {
            return finish("Can't reach ${tv.name}: ${e.message}")
        }

        bitrate = 3_000_000; waitKey = false
        lastRaise = android.os.SystemClock.elapsedRealtime(); lastSqueeze = 0
        val (w, h, dpi) = size()
        val pipe = VideoPipe(w, h)
        video = pipe
        display = projection!!.createVirtualDisplay("Orbit share", w, h, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, pipe.surface, null, handler)
        // Follow rotation: a landscape video on the phone becomes a full-screen picture on the TV.
        getSystemService(DisplayManager::class.java).registerDisplayListener(rotation, handler)
        if (withAudio) startAudio()
        state = "on"; message = ""
        getSystemService(NotificationManager::class.java).notify(ID, notification("Sharing your screen with ${tv.name}"))
    }

    private val rotation = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) {
            if (!active || id != android.view.Display.DEFAULT_DISPLAY) return
            val (w, h, dpi) = size()
            val old = video ?: return
            if (old.width == w && old.height == h) return
            Log.i(TAG, "Screen turned: ${w}x$h")
            val pipe = VideoPipe(w, h)
            video = pipe
            display?.resize(w, h, dpi)
            display?.surface = pipe.surface
            old.stop()
        }
    }

    /** Phone screen size scaled down to fit [MAX_SIZE], in multiples of 16 (what video encoders like). */
    private fun size(): Triple<Int, Int, Int> {
        val m = DisplayMetrics()
        @Suppress("DEPRECATION")
        getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(m)
        val scale = minOf(1f, MAX_SIZE.toFloat() / maxOf(m.widthPixels, m.heightPixels))
        val w = ((m.widthPixels * scale).toInt() / 16) * 16
        val h = ((m.heightPixels * scale).toInt() / 16) * 16
        lastPortrait = h > w
        return Triple(w, h, m.densityDpi)
    }

    /** One encoder at one size; replaced when the phone turns. */
    private inner class VideoPipe(val width: Int, val height: Int) {
        private val codec = MediaCodec.createEncoderByType("video/avc")
        val surface: Surface
        @Volatile private var running = true
        private val drain: Thread

        init {
            val f = MediaFormat.createVideoFormat("video/avc", width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)   // still screen: resend 10x/s
            }
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = codec.createInputSurface()
            codec.start()
            drain = Thread({ loop() }, "share-video").also { it.start() }
        }

        private fun loop() {
            val info = MediaCodec.BufferInfo()
            try {
                while (running && active) {
                    val i = codec.dequeueOutputBuffer(info, 100_000)
                    if (i < 0) continue
                    val buf = codec.getOutputBuffer(i)
                    if (buf != null && info.size > 0) {
                        val bytes = ByteArray(info.size)
                        buf.position(info.offset); buf.get(bytes)
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                            enqueue(CONTROL, 1) { it.writeInt(8); it.writeInt(width); it.writeInt(height) }
                            enqueue(CONTROL, 2) { it.writeInt(bytes.size); it.write(bytes) }
                        } else {
                            val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                            if (!key && (waitKey || congested())) {
                                // Dropped: the TV keeps the last picture until the next key frame arrives.
                            } else {
                                if (key) waitKey = false
                                enqueue(VIDEO, 3) { it.writeInt(bytes.size + 9); it.writeLong(info.presentationTimeUs); it.writeByte(if (key) 1 else 0); it.write(bytes) }
                            }
                            adapt(this)
                        }
                    }
                    codec.releaseOutputBuffer(i, false)
                }
            } catch (e: Exception) {
                if (running && active) { Log.w(TAG, "Video stopped", e); finish("The TV disconnected") }
            } finally {
                try { codec.stop() } catch (_: Exception) {}
                codec.release()
                surface.release()
            }
        }

        fun stop() { running = false }

        fun setBitrate(bps: Int) = try {
            codec.setParameters(android.os.Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bps) })
        } catch (_: Exception) {}

        fun requestKeyFrame() = try {
            codec.setParameters(android.os.Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (_: Exception) {}
    }

    // ---- Sending: one queue, one writer thread. When the Wi-Fi can't keep up, video frames are dropped
    // (then a fresh key frame is asked for) and the bitrate goes down; it creeps back up when the link is clear.

    private class Packet(val kind: Int, val bytes: ByteArray)
    private val CONTROL = 0; private val VIDEO = 1; private val AUDIO = 2
    private val BYE = Packet(-1, ByteArray(0))
    private val queue = java.util.concurrent.LinkedBlockingQueue<Packet>()
    private val queued = java.util.concurrent.atomic.AtomicLong()
    private var sender: Thread? = null
    @Volatile private var waitKey = false
    @Volatile private var bitrate = 3_000_000
    private var lastSqueeze = 0L
    private var lastRaise = 0L

    private fun congested() = queued.get() > 250_000          // about half a second of video waiting

    private fun adapt(pipe: VideoPipe) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (congested()) {
            if (now - lastSqueeze < 1000) return
            lastSqueeze = now; lastRaise = now
            queue.removeIf { it.kind == VIDEO || it.kind == AUDIO }
            queued.set(queue.sumOf { it.bytes.size.toLong() })
            waitKey = true
            bitrate = maxOf(600_000, (bitrate * 0.6).toInt())
            pipe.setBitrate(bitrate); pipe.requestKeyFrame()
            Log.i(TAG, "Wi-Fi is slow: bitrate down to ${bitrate / 1000} kbps")
        } else if (now - lastRaise > 5000 && now - lastSqueeze > 5000 && bitrate < 5_000_000) {
            lastRaise = now
            bitrate = minOf(5_000_000, (bitrate * 1.2).toInt())
            pipe.setBitrate(bitrate)
        }
    }

    private fun enqueue(kind: Int, type: Int, body: (DataOutputStream) -> Unit) {
        val b = java.io.ByteArrayOutputStream()
        DataOutputStream(b).use { it.writeByte(type); body(it) }
        val p = Packet(kind, b.toByteArray())
        queued.addAndGet(p.bytes.size.toLong())
        queue.offer(p)
    }

    private fun startSender() {
        val o = out ?: return
        queue.clear(); queued.set(0)
        sender = Thread({
            try {
                while (true) {
                    val p = queue.take()                       // finish() always ends with BYE
                    if (p === BYE) { o.writeByte(5); o.writeInt(0); o.flush(); break }
                    o.write(p.bytes)
                    queued.addAndGet(-p.bytes.size.toLong())
                    if (queue.isEmpty()) o.flush()
                }
            } catch (e: Exception) {
                if (active) { Log.w(TAG, "Send failed", e); handler.post { finish("The TV disconnected") } }
            }
        }, "share-send").also { it.start() }
    }

    private fun startAudio() {
        if (Build.VERSION.SDK_INT < 29) return
        val mp = projection ?: return
        audioThread = Thread({
            var rec: AudioRecord? = null
            try {
                val cfg = AudioPlaybackCaptureConfiguration.Builder(mp)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
                @Suppress("MissingPermission")
                val r = AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(48_000 * 4 / 5)
                    .setAudioPlaybackCaptureConfig(cfg).build()
                rec = r
                // AAC at 128 kbps instead of raw sound (1.5 Mbps): leaves the Wi-Fi for the picture.
                val f = MediaFormat.createAudioFormat("audio/mp4a-latm", 48_000, 2).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
                }
                val e = MediaCodec.createEncoderByType("audio/mp4a-latm")
                enc = e
                e.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                e.start()
                r.startRecording()
                val chunk = ByteArray(3840)   // 20 ms
                val info = MediaCodec.BufferInfo()
                var pts = 0L
                while (active) {
                    val n = r.read(chunk, 0, chunk.size)
                    if (n <= 0) continue
                    val i = e.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        e.getInputBuffer(i)!!.apply { clear(); put(chunk, 0, n) }
                        e.queueInputBuffer(i, 0, n, pts, 0)
                        pts += n * 1_000_000L / (48_000 * 4)
                    }
                    while (true) {
                        val o = e.dequeueOutputBuffer(info, 0)
                        if (o < 0) { if (o == MediaCodec.INFO_TRY_AGAIN_LATER) break else continue }
                        val ob = e.getOutputBuffer(o)
                        if (ob != null && info.size > 0) {
                            val bytes = ByteArray(info.size)
                            ob.position(info.offset); ob.get(bytes)
                            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0)
                                enqueue(CONTROL, 6) { it.writeInt(bytes.size); it.write(bytes) }
                            else if (!congested())
                                enqueue(AUDIO, 7) { it.writeInt(bytes.size); it.write(bytes) }
                        }
                        e.releaseOutputBuffer(o, false)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Sound capture stopped", e)
            } finally {
                try { rec?.stop() } catch (_: Exception) {}
                rec?.release()
                try { enc?.stop() } catch (_: Exception) {}
                try { enc?.release() } catch (_: Exception) {}
            }
        }, "share-audio").also { it.start() }
    }

    private var enc: MediaCodec? = null

    @Synchronized
    private fun finish(reason: String) {
        if (state == "off" && !active) return
        Log.i(TAG, "Share finished: $reason")
        active = false
        state = "off"; message = reason
        try { getSystemService(DisplayManager::class.java).unregisterDisplayListener(rotation) } catch (_: Exception) {}
        // Say goodbye (skipping anything still waiting), give it a moment to leave, then hang up.
        queue.clear(); queue.offer(BYE)
        sender?.let { if (it !== Thread.currentThread()) try { it.join(500) } catch (_: Exception) {} }
        sender = null
        try { socket?.close() } catch (_: Exception) {}
        video?.stop(); video = null
        try { display?.release() } catch (_: Exception) {}
        display = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (active) finish("Stopped")
        thread.quitSafely()
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Screen sharing", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, ScreenShareService::class.java).setAction("stop"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 2, Intent(this, RemoteActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("Screen sharing")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }
}
