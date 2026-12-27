package dev.orbit.launcher

import android.content.Context
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Shown by Orbit Browser instead of the bare error page when a page can't load. Says what is
 * wrong, offers Try again and Home, and tries again by itself when the network comes back.
 */
class OfflinePanel(
    ctx: Context,
    private val handler: Handler,
    private val onRetry: (url: String) -> Unit,
    onHome: () -> Unit,
) : LinearLayout(ctx) {

    private enum class Net { OFF, NO_INTERNET, OK }

    private val dp = resources.displayMetrics.density
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val title = TextView(ctx)
    private val detail = TextView(ctx)
    private val retry = button("Try again") { tryAgain() }
    private val home = button("Home", onHome)
    private var url = ""
    private var net = Net.OK

    val showing get() = visibility == View.VISIBLE

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setBackgroundResource(R.drawable.home_bg)
        visibility = View.GONE
        clipChildren = false
        retry.isActivated = true
        retry.setTextColor(0xFF0B1020.toInt())
        isClickable = true   // touches must not reach the page behind
        addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_line_wifi_off)
            setColorFilter(0xFFFFB86B.toInt())
        }, LayoutParams(px(72), px(72)))
        addView(title.apply {
            textSize = 38f
            gravity = Gravity.CENTER
            typeface = MEDIUM
            setTextColor(ctx.getColor(R.color.text))
            setPadding(px(48), px(14), px(48), 0)
        })
        addView(detail.apply {
            textSize = 21f
            gravity = Gravity.CENTER
            setTextColor(ctx.getColor(R.color.text_dim))
            setPadding(px(48), px(8), px(48), px(36))
        })
        addView(LinearLayout(ctx).apply {
            gravity = Gravity.CENTER
            clipChildren = false   // the highlight ring is drawn just outside the button
            addView(retry, LayoutParams(LayoutParams.WRAP_CONTENT, px(60)).apply { marginEnd = px(24) })
            addView(home, LayoutParams(LayoutParams.WRAP_CONTENT, px(60)))
        })
        // The highlight can't leave the two buttons.
        for (b in listOf(retry, home)) { b.nextFocusUpId = b.id; b.nextFocusDownId = b.id }
        retry.nextFocusLeftId = retry.id; retry.nextFocusRightId = home.id
        home.nextFocusLeftId = retry.id; home.nextFocusRightId = home.id
    }

    fun show(failedUrl: String) {
        url = failedUrl
        net = current()
        describe()
        val first = !showing
        visibility = View.VISIBLE
        if (first) retry.requestFocus()
    }

    fun hide() {
        handler.removeCallbacks(autoRetry)
        visibility = View.GONE
    }

    fun focus() { if (!hasFocus()) retry.requestFocus() }

    /** Arrow / OK from the phone remote (the TV remote moves the highlight by itself). */
    fun key(k: String) {
        when (k) {
            "left" -> retry.requestFocus()
            "right" -> home.requestFocus()
            "ok" -> (if (home.isFocused) home else retry).performClick()
        }
    }

    // ------------------------------------------------------------------ network

    private val autoRetry = Runnable { if (showing) tryAgain() }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) = update(Net.OFF)
        override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) = update(state(c))
    }

    fun start() = cm.registerDefaultNetworkCallback(callback, handler)
    fun stop() = try { cm.unregisterNetworkCallback(callback) } catch (_: IllegalArgumentException) {}

    private fun current() = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }?.let { state(it) } ?: Net.OFF

    private fun state(c: NetworkCapabilities) =
        if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) Net.OK else Net.NO_INTERNET

    private fun update(now: Net) {
        val before = net
        net = now
        if (!showing || now == before) return
        describe()
        handler.removeCallbacks(autoRetry)
        // One try each time it gets better: when Wi-Fi is back, and again when Android sees internet on it.
        if (now > before) handler.postDelayed(autoRetry, 1000)
    }

    fun tryAgain() {
        handler.removeCallbacks(autoRetry)
        detail.text = "Trying again..."
        onRetry(url)
    }

    private fun describe() {
        val youtube = hostOf(url).endsWith("youtube.com")
        val back = if (youtube) "YouTube will open by itself when it\u2019s back." else "The page will open by itself when it\u2019s back."
        when (net) {
            Net.OFF -> { title.text = "The TV is not connected to Wi-Fi"; detail.text = back }
            Net.NO_INTERNET -> { title.text = "Wi-Fi is on, but there is no internet"; detail.text = back }
            Net.OK -> {
                title.text = if (youtube) "YouTube did not open" else "This page did not open"
                detail.text = if (youtube) "Try again in a moment." else "Check the address, or try again in a moment."
            }
        }
    }

    private fun hostOf(u: String) = android.net.Uri.parse(u).host.orEmpty()

    // ------------------------------------------------------------------ views

    private fun button(label: String, onClick: () -> Unit) = TextView(context).apply {
        id = View.generateViewId()
        text = label
        textSize = 21f
        typeface = MEDIUM
        gravity = Gravity.CENTER
        setTextColor(context.getColor(R.color.text))
        setPadding(px(34), 0, px(34), 0)
        setBackgroundResource(R.drawable.button_bg)
        foreground = context.getDrawable(R.drawable.focus_ring)
        isFocusable = true
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun px(v: Int) = (v * dp).toInt()

    companion object {
        private val MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}
