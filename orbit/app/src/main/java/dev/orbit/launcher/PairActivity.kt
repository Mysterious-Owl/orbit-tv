package dev.orbit.launcher

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/** Set by the web server when a phone pairs, so the pairing screen can say so and close. */
object Pairing {
    @Volatile var lastAt = 0L   // SystemClock.elapsedRealtime()
}

/**
 * Full-screen "connect your phone": QR code on the left, address and pairing code on the right,
 * large enough to read from the sofa. The code works only while this screen is open ([PhoneAuth]).
 * Closes by itself once a phone has paired, or with Back.
 */
class PairActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var auth: PhoneAuth
    private lateinit var qr: ImageView
    private lateinit var title: TextView
    private lateinit var line1: TextView
    private lateinit var line2: TextView
    private lateinit var pin: TextView
    private var shown = ""
    private var openedAt = 0L
    private var dp = 1f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        auth = Phones.auth(this)
        dp = resources.displayMetrics.density
        openedAt = SystemClock.elapsedRealtime()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // 960dp wide: 64 edge + 300 code + 64 gap + 468 text + 64 edge
        val root = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(64), px(40), px(64), px(40))
        }
        qr = ImageView(this).apply {
            background = GradientDrawable().apply { cornerRadius = 24 * dp; setColor(Color.WHITE) }
            setPadding(px(26), px(26), px(26), px(26))
            contentDescription = "Code to scan with your phone camera"
        }
        root.addView(qr, LinearLayout.LayoutParams(px(300), px(300)).apply { marginEnd = px(64) })

        val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        title = text(36f, R.color.text).apply { typeface = MEDIUM }
        line1 = text(20f, R.color.text_dim).apply { setPadding(0, px(20), 0, 0) }
        line2 = text(20f, R.color.text_dim).apply { setPadding(0, px(8), 0, 0) }
        pin = text(58f, R.color.text).apply {
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.07f
            setPadding(0, px(10), 0, 0)
        }
        for (v in listOf(title, line1, line2, pin)) side.addView(v)
        root.addView(side, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        if (Pairing.lastAt <= openedAt) auth.openScreen()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        auth.closeScreen()
        super.onPause()
    }

    /** Watches for a phone that has paired, and for the TV going on or off the network. */
    private val tick = object : Runnable {
        override fun run() {
            if (Pairing.lastAt > openedAt) {
                title.text = "Phone connected"
                line1.text = "You can use the phone as a remote now."
                for (v in listOf(qr, line2, pin)) v.visibility = View.GONE
                handler.postDelayed({ finish() }, 2500)
                return
            }
            show(auth.code())
            handler.postDelayed(this, 1000)
        }
    }

    private fun show(code: String?) {
        val url = Net.remoteUrl(code)
        val state = "$url|$code"
        if (state == shown) return
        shown = state
        val on = if (url != null && code != null) View.VISIBLE else View.GONE
        for (v in listOf(qr, line2, pin)) v.visibility = on
        if (url == null) {
            title.text = "The TV is not connected to Wi-Fi"
            line1.text = "The code will show here when the TV is back on the network."
            return
        }
        if (code == null) {
            title.text = "Too many wrong codes"
            line1.text = "Press Back and open Phone again for a new code. If it was not you, someone else on this Wi-Fi is trying to pair."
            return
        }
        title.text = getString(R.string.pair_title)
        line1.text = "Join the same Wi-Fi, then scan the code."
        // Typed in the app, the code is never sent unencrypted.
        line2.text = "Or type it in the Orbit Remote app, or at ${url.substringAfter("://").substringBefore("/")}:"
        pin.text = spaced(code)
        pin.contentDescription = "Pairing code " + code.toList().joinToString(" ")
        qr.setImageBitmap(qrCode(url, px(248)))
    }

    private fun text(size: Float, color: Int) = TextView(this).apply {
        textSize = size
        setTextColor(getColor(color))
    }

    private fun px(v: Int) = (v * dp).toInt()

    private fun qrCode(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 0))
        val dark = getColor(R.color.bg_top)
        val px = IntArray(size * size) { i -> if (m[i % size, i / size]) dark else Color.WHITE }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.RGB_565)
    }

    companion object {
        private val MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        /** "482916" as "482 916", easier to read across a room. */
        fun spaced(pin: String) = pin.chunked(3).joinToString(" ")
    }
}
