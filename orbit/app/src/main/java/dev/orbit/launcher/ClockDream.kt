package dev.orbit.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.service.dreams.DreamService
import android.text.format.DateFormat
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Date
import kotlin.random.Random

/**
 * Orbit's screensaver: black screen, large dimmed clock and date.
 * Dims the backlight, and nudges the text to a new spot every minute.
 * Any remote key wakes the TV (non-interactive dream).
 */
class ClockDream : DreamService() {

    private lateinit var box: LinearLayout
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private var registered = false

    private val tick = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            update()
            move()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = false   // lower backlight while the screensaver runs

        val dp = resources.displayMetrics.density
        clock = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 96f
            fontFamily("sans-serif-thin")
            gravity = Gravity.CENTER
        }
        date = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 22f
            fontFamily("sans-serif-light")
            gravity = Gravity.CENTER
            alpha = 0.7f
        }
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            alpha = 0.55f
            addView(clock)
            addView(date)
            setPadding(0, 0, 0, (8 * dp).toInt())
        }
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(box, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ))
        }
        setContentView(root)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        update()
        registerReceiver(tick, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        })
        registered = true
    }

    override fun onDreamingStopped() {
        if (registered) {
            unregisterReceiver(tick)
            registered = false
        }
        super.onDreamingStopped()
    }

    private fun update() {
        val now = Date()
        clock.text = DateFormat.format(if (Prefs(this).use24h) "HH:mm" else "h:mm", now)
        date.text = DateFormat.format("EEEE, d MMMM", now)
    }

    /** Small random shift so the text never sits on the same pixels for long. */
    private fun move() {
        val dp = resources.displayMetrics.density
        val range = 120 * dp
        box.animate()
            .translationX(Random.nextFloat() * 2 * range - range)
            .translationY(Random.nextFloat() * range - range / 2)
            .setDuration(2000)
            .start()
    }

    private fun TextView.fontFamily(name: String) {
        typeface = android.graphics.Typeface.create(name, android.graphics.Typeface.NORMAL)
    }
}
