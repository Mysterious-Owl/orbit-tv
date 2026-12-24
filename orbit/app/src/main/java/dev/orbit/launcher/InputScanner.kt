package dev.orbit.launcher

import android.content.Context
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.media.tv.TvView
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.FrameLayout

/**
 * Finds which HDMI/AV inputs have a live signal: tunes each one in a tiny, muted
 * TvView and waits for video. This TV's hardware layer doesn't report cable state,
 * and the vendor services that know are blocked for apps, so a signal check is the
 * only reliable way. Runs on the UI thread with callbacks; never blocks.
 */
class InputScanner(private val ctx: Context, private val host: FrameLayout) {

    private val main = Handler(Looper.getMainLooper())
    private var view: TvView? = null
    private var ids: List<String> = emptyList()
    private var index = -1
    private val results = LinkedHashMap<String, Boolean>()
    private var onDone: ((Map<String, Boolean>) -> Unit)? = null

    val running get() = view != null

    private val timeout = Runnable { record(false) }

    fun scan(done: (Map<String, Boolean>) -> Unit) {
        if (running) return
        val tim = ctx.getSystemService(TvInputManager::class.java) ?: return
        ids = tim.tvInputList
            .filter { it.isPassthroughInput && !it.isHidden(ctx) && SourceProbe.typeName(it.type) in setOf("hdmi", "av") }
            .map { it.id }
        if (ids.isEmpty()) return

        onDone = done
        results.clear()
        index = -1
        val tv = TvView(ctx)
        tv.setStreamVolume(0f)
        tv.setCallback(object : TvView.TvInputCallback() {
            override fun onVideoAvailable(inputId: String) {
                if (current() == inputId) record(true)
            }
            override fun onConnectionFailed(inputId: String) {
                if (current() == inputId) record(false)
            }
            override fun onDisconnected(inputId: String) {
                if (current() == inputId) record(false)
            }
        })
        // 1x1 px in a corner: hardware video is drawn at the view's bounds, so nothing shows.
        host.addView(tv, FrameLayout.LayoutParams(1, 1))
        view = tv
        next()
    }

    /** Stop early (e.g. the user left the home screen). Keeps nothing from a partial run. */
    fun cancel() {
        main.removeCallbacks(timeout)
        val tv = view ?: return
        view = null
        onDone = null
        tv.reset()
        host.removeView(tv)
    }

    private fun current(): String? = ids.getOrNull(index)

    private fun record(live: Boolean) {
        val id = current() ?: return
        if (results.containsKey(id)) return
        main.removeCallbacks(timeout)
        results[id] = live
        next()
    }

    private fun next() {
        val tv = view ?: return
        index++
        if (index >= ids.size) {
            finish()
            return
        }
        val id = ids[index]
        tv.tune(id, TvContract.buildChannelUriForPassthroughInput(id))
        main.postDelayed(timeout, PER_INPUT_MS)
    }

    private fun finish() {
        val tv = view ?: return
        view = null
        tv.reset()
        host.removeView(tv)
        InputDetect.known = HashMap(results)
        InputDetect.lastScan = SystemClock.elapsedRealtime()
        onDone?.invoke(results)
        onDone = null
    }

    companion object {
        /** HDMI devices usually lock in 1-2 s; allow some headroom. */
        const val PER_INPUT_MS = 4000L
        /** Re-scan automatically at most this often when the home screen opens. */
        const val AUTO_INTERVAL_MS = 10 * 60 * 1000L
    }
}
