package dev.orbit.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.MediaController
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Video / music player for Orbit Files and the phone's Files tab.
 * Plays a playlist with repeat (off / all / one) and shuffle; the phone controls it through [Player].
 * OK = play/pause, Left/Right = back/forward 10 s, Up/Down or media next/previous = other item, Back = close.
 */
class PlayerActivity : Activity() {
    private lateinit var video: VideoView
    private lateinit var controls: MediaController
    private lateinit var title: TextView
    private lateinit var audioCard: TextView
    private val handler = Handler(Looper.getMainLooper())

    var items: List<String> = emptyList(); private set
    var index = 0; private set
    var loop = "off"; private set
    var shuffle = false; private set
    private var failures = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val dp = resources.displayMetrics.density
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        video = VideoView(this)
        root.addView(video, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        audioCard = TextView(this).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f); gravity = Gravity.CENTER
            setPadding((40 * dp).toInt(), 0, (40 * dp).toInt(), 0); visibility = View.GONE
        }
        root.addView(audioCard, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        title = TextView(this).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setBackgroundColor(0x99000000.toInt())
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
        }
        root.addView(title, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            setMargins((24 * dp).toInt(), (20 * dp).toInt(), 0, 0)
        })
        setContentView(root)
        controls = MediaController(this)
        controls.setAnchorView(video)
        video.setMediaController(controls)
        video.setOnPreparedListener { failures = 0; video.start(); controls.show(3000) }
        video.setOnCompletionListener { finished() }
        video.setOnErrorListener { _, _, _ ->
            toast("Can't play ${File(items.getOrNull(index) ?: "").name}")
            failures++
            if (failures >= items.size) finish() else handler.post { next(auto = true) }
            true
        }
        Player.current = this
        load(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        load(intent)
    }

    private fun load(i: Intent) {
        val list = i.getStringArrayExtra("list")?.toList()?.takeIf { it.isNotEmpty() }
            ?: listOfNotNull(i.getStringExtra("path"))
        if (list.isEmpty()) { finish(); return }
        loop = i.getStringExtra("loop") ?: "off"
        shuffle = i.getBooleanExtra("shuffle", false)
        val start = i.getIntExtra("index", 0).coerceIn(0, list.size - 1)
        items = if (shuffle) listOf(list[start]) + (list - list[start]).shuffled() else list
        failures = 0
        play(if (shuffle) 0 else start)
    }

    private fun play(i: Int) {
        index = i
        val f = File(items[i])
        val audio = Files.kind(f) == "audio"
        audioCard.text = if (audio) "\u266A\n${f.nameWithoutExtension}" else ""
        audioCard.visibility = if (audio) View.VISIBLE else View.GONE
        showTitle()
        video.setVideoURI(Uri.fromFile(f))
    }

    private fun showTitle() {
        val f = File(items.getOrNull(index) ?: return)
        title.text = if (items.size > 1) "${index + 1}/${items.size}  ${f.name}" else f.name
        title.visibility = View.VISIBLE
        handler.removeCallbacks(hideTitle)
        handler.postDelayed(hideTitle, 4000)
    }

    private val hideTitle = Runnable { title.visibility = View.GONE }

    private fun finished() {
        when {
            loop == "one" -> { video.seekTo(0); video.start() }
            index < items.size - 1 -> play(index + 1)
            loop == "all" -> play(0)
            else -> finish()
        }
    }

    fun next(auto: Boolean = false) {
        if (index < items.size - 1) play(index + 1)
        else if (loop == "all" || !auto) play(0)
        else finish()
    }

    fun prev() {
        if (video.currentPosition > 5000) { video.seekTo(0); return }
        play(if (index > 0) index - 1 else items.size - 1)
    }

    fun toggle() {
        if (video.isPlaying) video.pause() else video.start()
        controls.show(3000)
    }

    fun setLoop(mode: String) { loop = mode; toast("Repeat: " + mapOf("off" to "off", "all" to "playlist", "one" to "this item")[mode]) }

    fun seekBy(ms: Int) {
        val d = video.duration
        video.seekTo((video.currentPosition + ms).coerceIn(0, if (d > 0) d else Int.MAX_VALUE))
        controls.show(3000)
    }

    fun status(): JSONObject = JSONObject()
        .put("active", true)
        .put("playing", video.isPlaying)
        .put("index", index)
        .put("count", items.size)
        .put("title", File(items.getOrNull(index) ?: "").name)
        .put("pos", video.currentPosition)
        .put("dur", video.duration.coerceAtLeast(0))
        .put("loop", loop)
        .put("shuffle", shuffle)
        .put("items", JSONArray(items.map { File(it).name }))

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN) {
            when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { toggle(); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(10_000); return true }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-10_000); return true }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT -> { if (items.size > 1) { next(); return true } }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { if (items.size > 1) { prev(); return true } }
            }
        }
        return super.dispatchKeyEvent(e)
    }

    override fun onPause() {
        video.pause()
        super.onPause()
    }

    override fun onDestroy() {
        if (Player.current === this) Player.current = null
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}

/** Bridge between the phone server (background threads) and the player on screen. */
object Player {
    @Volatile var current: PlayerActivity? = null
    private val main = Handler(Looper.getMainLooper())

    fun start(ctx: Context, paths: List<String>, index: Int = 0, loop: String = "off", shuffle: Boolean = false) {
        ctx.startActivity(Intent(ctx, PlayerActivity::class.java)
            .putExtra("list", paths.toTypedArray()).putExtra("index", index)
            .putExtra("loop", loop).putExtra("shuffle", shuffle)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    /** Runs on the main thread and waits briefly, so the reply shows the new state. */
    fun <T> onMain(block: (PlayerActivity?) -> T): T? {
        var result: T? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        main.post { try { result = block(current) } finally { latch.countDown() } }
        latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
        return result
    }

    fun status(): JSONObject = onMain { it?.status() } ?: JSONObject().put("active", false)

    fun command(cmd: String, value: String?): Boolean = onMain { p ->
        p ?: return@onMain false
        when (cmd) {
            "toggle" -> p.toggle()
            "next" -> p.next()
            "prev" -> p.prev()
            "stop" -> p.finish()
            "loop" -> p.setLoop(value?.takeIf { it in setOf("off", "all", "one") } ?: "off")
            "seek" -> p.seekBy(value?.toIntOrNull() ?: 0)
            else -> return@onMain false
        }
        true
    } ?: false
}
