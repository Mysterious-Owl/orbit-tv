package dev.orbit.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.math.min

/**
 * Orbit Browser: a light browser built on the TV's own WebView (Chrome engine),
 * made for a 1 GB TV and a D-pad remote.
 *
 *  - Arrows move a mouse cursor, OK clicks (hold OK + arrows to drag), the
 *    cursor scrolls the page at the screen edges. Back goes back.
 *  - youtube.com/tv runs in "TV mode": arrows go straight to the page. The phone's touchpad still moves
 *    the pointer there, and Menu switches the arrows between YouTube and the pointer.
 *  - Ads: host blocklist ([AdBlock]) and a YouTube ad script ([YouTubeAds]).
 *  - Memory guard: if the TV runs low on memory the page is stopped before
 *    Android starts killing system processes (which made the TV restart with Firefox).
 *  - Runs in its own process and closes itself when you leave it, so it
 *    holds no memory in the background.
 */
class BrowserActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private lateinit var bar: LinearLayout
    private lateinit var urlBar: EditText
    private lateinit var star: TextView
    private lateinit var progress: ProgressBar
    private lateinit var cursor: CursorView
    private lateinit var offline: OfflinePanel
    private var loadFailed = false   // the page behind [offline] is an error page; cleared by every new load
    private lateinit var bprefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())
    private var dp = 1f

    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private var tvMode = false
    private var tvPointer = false   // TV mode: the arrows move the pointer (Menu turns it on and off)
    private var uaIsTv = false
    private lateinit var normalUa: String

    // cursor / touch state
    private val held = HashSet<Int>()
    private var holdStart = 0L
    private var looping = false
    private var touchDown = false
    private var touchDownTime = 0L
    private var pendingScrollX = 0f
    private var pendingScrollY = 0f
    private var backDownAt = 0L

    // ------------------------------------------------------------------ lifecycle

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        try {
            WebView.setDataDirectorySuffix("browser")
        } catch (_: Exception) {}
        super.onCreate(savedInstanceState)
        dp = resources.displayMetrics.density
        bprefs = getSharedPreferences("browser", Context.MODE_PRIVATE)
        AdBlock.init(this)
        buildUi()
        setupWeb()
        offline.start()
        registerReceiver(cmdReceiver, IntentFilter(BrowserLink.ACTION_CMD), BrowserLink.PERMISSION, handler)

        val url = intent?.dataString
        val last = bprefs.getString("last", null)
        val lastAt = bprefs.getLong("lastAt", 0)
        when {
            WebUrl.ok(url) -> go(url!!)
            last != null && System.currentTimeMillis() - lastAt < RESTORE_MS -> go(last)
            else -> showStart()
        }
        web.requestFocus()   // not the address bar, or the keyboard pops up at start
        handler.post(memCheck)
        handler.postDelayed(playCheck, 5000)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.dataString?.let { go(it) }
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        sendState(true)
    }

    override fun onPause() {
        sendState(false)
        web.onPause()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        // Leaving the browser (Home, another app, screensaver): save the page and
        // close completely so the TV gets all the memory back.
        saveLast()
        if (!isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        offline.stop()
        try { unregisterReceiver(cmdReceiver) } catch (_: Exception) {}
        CookieManager.getInstance().flush()
        web.destroy()
        super.onDestroy()
        Process.killProcess(Process.myPid())
    }

    private fun sendState(visible: Boolean) {
        sendBroadcast(Intent(this, BrowserStateReceiver::class.java).putExtra("visible", visible))
    }

    private fun saveLast() {
        val u = web.url
        val e = bprefs.edit()
        if (u != null && u.startsWith("http")) e.putString("last", u).putLong("lastAt", System.currentTimeMillis())
        else e.remove("last")
        e.apply()
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF161B26.toInt())
            setPadding((6 * dp).toInt(), 0, (6 * dp).toInt(), 0)
        }
        bar.addView(button("\u2190") { goBack() })
        bar.addView(button("\u2192") { if (web.canGoForward()) web.goForward() })
        bar.addView(button("\u27F3") { web.reload() })
        bar.addView(button("\u2302") { showStart() })
        urlBar = EditText(this).apply {
            isSingleLine = true
            textSize = 15f
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF8A93A6.toInt())
            hint = "Search or type a web address"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_FULLSCREEN
            setSelectAllOnFocus(true)
            setPadding((14 * dp).toInt(), (6 * dp).toInt(), (14 * dp).toInt(), (6 * dp).toInt())
            val box = GradientDrawable().apply {
                cornerRadius = 18 * dp
                setColor(0xFF262D3D.toInt())
            }
            background = box
            // A blue ring shows that the address bar is selected (e.g. from the phone's "Address bar" button).
            setOnFocusChangeListener { _, has -> box.setStroke(if (has) (2 * dp).toInt() else 0, 0xFF6EA8FF.toInt()) }
            setOnEditorActionListener { _, _, _ ->
                go(BrowserLink.fixUrl(text.toString())); true
            }
        }
        bar.addView(urlBar, LinearLayout.LayoutParams(0, (36 * dp).toInt(), 1f).apply {
            marginStart = (6 * dp).toInt(); marginEnd = (6 * dp).toInt()
        })
        star = button("\u2606") { toggleBookmark() }
        bar.addView(star)
        bar.addView(button("\u2715") { finish() })

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.INVISIBLE
        }

        web = WebView(this)
        column.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (46 * dp).toInt()))
        column.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (3 * dp).toInt()))
        column.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(column)
        cursor = CursorView(this)
        root.addView(cursor)
        offline = OfflinePanel(this, handler, onRetry = { go(it) }, onHome = {
            startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        })
        root.addView(offline)
        setContentView(root)
    }

    private fun button(symbol: String, action: () -> Unit) = TextView(this).apply {
        text = symbol
        textSize = 20f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        isFocusable = false
        minWidth = (44 * dp).toInt()
        setPadding((8 * dp).toInt(), 0, (8 * dp).toInt(), 0)
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    // ------------------------------------------------------------------ WebView

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWeb() {
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.mediaPlaybackRequiresUserGesture = false
        s.setSupportMultipleWindows(false)       // target=_blank opens in the same page
        s.loadWithOverviewMode = true
        s.useWideViewPort = true
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        // Look like normal Chrome (some sites refuse "wv" WebViews, e.g. Google sign-in).
        normalUa = s.userAgentString.replace("; wv", "").replace(Regex("Version/\\S+ "), "")
        s.userAgentString = normalUa
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)

        web.isFocusable = true
        web.isFocusableInTouchMode = true
        web.setBackgroundColor(Color.WHITE)

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(web, YouTubeAds.SCRIPT, YouTubeAds.ORIGINS)
            docStartScript = true
        }

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                if (AdBlock.blocked(req.url)) {
                    return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(),
                        ByteArrayInputStream(ByteArray(0)))
                }
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val u = req.url
                val scheme = u.scheme ?: return false
                if (scheme == "http" || scheme == "https") {
                    if (req.isForMainFrame && needsUaSwitch(u.toString())) {
                        go(u.toString()); return true
                    }
                    return false
                }
                // Keep everything inside the browser: no jumping to the YouTube app, Play Store etc.
                if (scheme == "intent") {
                    val fallback = try {
                        Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url")
                    } catch (_: Exception) { null }
                    WebUrl.fallback(req.isForMainFrame, fallback)?.let { go(it) }
                }
                return true
            }

            override fun onReceivedError(view: WebView, req: WebResourceRequest, error: WebResourceError) {
                if (req.isForMainFrame) showOffline(req.url.toString())
            }

            // The message stays up while a new try is loading, and goes when a page really shows.
            override fun onPageCommitVisible(view: WebView, url: String) = hideOffline()

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                setTvMode(isTvSite(url))
                if (!docStartScript && isYouTube(url)) view.evaluateJavascript(YouTubeAds.SCRIPT, null)
                if (!urlBar.hasFocus()) urlBar.setText(if (url.startsWith("http")) url else "")
                progress.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView, url: String) {
                progress.visibility = View.INVISIBLE
                updateStar()
                hideOffline()
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            // Only the YouTube ad script's notes go to the log (adb logcat -s OrbitYT); page chatter is dropped.
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                val t = m.message() ?: return true
                if (t.startsWith("OrbitYT:")) Log.i("OrbitYT", t.removePrefix("OrbitYT: "))
                return true
            }

            override fun onProgressChanged(view: WebView, p: Int) {
                progress.progress = p
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) { callback.onCustomViewHidden(); return }
                customView = view
                customCallback = callback
                root.addView(view, 1, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                cursor.hide()
            }

            override fun onHideCustomView() = exitFullscreen()

            override fun onCloseWindow(window: WebView) = showStart()

            override fun getDefaultVideoPoster(): Bitmap =
                Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }

        web.setDownloadListener { url, ua, cd, mime, length -> askDownload(url, ua, cd, mime, length) }
    }

    private var docStartScript = false

    private fun exitFullscreen() {
        val v = customView ?: return
        root.removeView(v)
        customView = null
        customCallback?.onCustomViewHidden()
        customCallback = null
    }

    private fun isYouTube(url: String) = Uri.parse(url).host?.endsWith("youtube.com") == true
    private fun isTvSite(url: String): Boolean {
        val u = Uri.parse(url)
        return u.host?.endsWith("youtube.com") == true && (u.path ?: "").startsWith("/tv")
    }
    private fun needsUaSwitch(url: String) = isTvSite(url) != uaIsTv

    /** Load a page, switching to a TV user agent for youtube.com/tv (YouTube's TV layout). */
    private fun go(url: String) {
        if (url.isEmpty()) return
        // Every address goes through here: typed, from the phone, from another app, from a page.
        if (!WebUrl.ok(url)) { toast("Orbit Browser only opens web pages"); return }
        val tv = isTvSite(url)
        if (tv != uaIsTv) {
            web.settings.userAgentString = if (tv) TV_UA else normalUa
            uaIsTv = tv
        }
        hideKeyboard()
        if (offline.showing) offline.focus() else web.requestFocus()
        loadFailed = false
        web.loadUrl(url)
    }

    private fun showOffline(url: String) {
        loadFailed = true
        exitFullscreen()
        cursor.hide()
        // Below the top bar when it shows, so the address can still be corrected (Menu).
        (offline.layoutParams as FrameLayout.LayoutParams).topMargin = if (isTvSite(url)) 0 else (46 * dp).toInt()
        offline.requestLayout()
        offline.show(url)
    }

    private fun hideOffline() {
        if (loadFailed || !offline.showing) return
        offline.hide()
        web.requestFocus()
        if (!tvMode) { cursor.show(); resetCursorTimer() }
    }

    private fun setTvMode(on: Boolean) {
        tvMode = on
        tvPointer = false
        bar.visibility = if (on) View.GONE else View.VISIBLE
        if (on || offline.showing) cursor.hide() else cursor.show()
        resetCursorTimer()
    }

    // ------------------------------------------------------------------ start page & bookmarks

    private fun bookmarks(): MutableList<Pair<String, String>> =
        (bprefs.getString("bookmarks", null) ?: "").lines().filter { it.contains('\t') }
            .map { it.substringBefore('\t') to it.substringAfter('\t') }.toMutableList()

    private fun saveBookmarks(list: List<Pair<String, String>>) =
        bprefs.edit().putString("bookmarks", list.joinToString("\n") { "${it.first}\t${it.second}" }).apply()

    private fun toggleBookmark() {
        val u = web.url ?: return
        if (!u.startsWith("http")) return
        val list = bookmarks()
        val i = list.indexOfFirst { it.second == u }
        if (i >= 0) {
            list.removeAt(i); toast("Bookmark removed")
        } else {
            list.add((web.title?.takeIf { it.isNotBlank() } ?: Uri.parse(u).host ?: u).take(60) to u)
            toast("Bookmarked")
        }
        saveBookmarks(list)
        updateStar()
    }

    private fun updateStar() {
        val u = web.url
        star.text = if (u != null && bookmarks().any { it.second == u }) "\u2605" else "\u2606"
    }

    private fun showStart() {
        exitFullscreen()
        loadFailed = false
        hideOffline()
        if (uaIsTv) { web.settings.userAgentString = normalUa; uaIsTv = false }
        setTvMode(false)
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
        val tiles = StringBuilder()
        val fixed = listOf(
            "YouTube (TV layout)" to "https://www.youtube.com/tv",
            "YouTube" to "https://m.youtube.com/",
            "Google" to "https://www.google.com/",
            "Wikipedia" to "https://en.m.wikipedia.org/",
        )
        for ((t, u) in fixed + bookmarks()) {
            tiles.append("<a class=t href=\"${esc(u)}\"><b>${esc(t)}</b><span>${esc(Uri.parse(u).host ?: "")}</span></a>")
        }
        val html = """<!doctype html><html><head><meta name=viewport content="width=device-width,initial-scale=1">
<style>
body{margin:0;background:#0f131c;color:#eef1f7;font-family:sans-serif;padding:28px 40px}
h1{font-weight:300;font-size:30px;margin:0 0 18px}
form{margin:0 0 22px}input{width:60%;font-size:18px;padding:10px 16px;border-radius:22px;border:0;background:#262d3d;color:#fff}
.g{display:flex;flex-wrap:wrap;gap:14px}
.t{display:block;width:190px;padding:16px;border-radius:12px;background:#1c2232;color:#eef1f7;text-decoration:none}
.t b{display:block;font-size:17px;font-weight:500;margin-bottom:6px}.t span{font-size:13px;color:#8a93a6}
p{color:#8a93a6;font-size:14px;margin-top:26px}
</style></head><body><h1>Orbit Browser</h1>
<form action="https://www.google.com/search"><input name=q placeholder="Search Google"></form>
<div class=g>$tiles</div>
<p>Arrows move the cursor, OK clicks, hold OK + arrows to drag. Back goes back.
Use &#9734; in the top bar to bookmark a page. Ads blocked from ${AdBlock.count} sites.</p>
</body></html>"""
        web.loadDataWithBaseURL(START_URL, html, "text/html", "utf-8", START_URL)
        urlBar.setText("")
    }

    // ------------------------------------------------------------------ keys & cursor

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val code = e.keyCode
        val down = e.action == KeyEvent.ACTION_DOWN

        if (code == KeyEvent.KEYCODE_BACK) {
            if (down) {
                if (e.repeatCount == 0) backDownAt = SystemClock.uptimeMillis()
            } else {
                val long = SystemClock.uptimeMillis() - backDownAt > LONG_PRESS_MS
                onBack(long)
            }
            return true
        }
        if (offline.showing && code != KeyEvent.KEYCODE_MENU) return super.dispatchKeyEvent(e)
        // Keys from the on-screen keyboard (e.g. its Enter) belong to the text box, not the cursor.
        if (urlBar.hasFocus() || e.deviceId == android.view.KeyCharacterMap.VIRTUAL_KEYBOARD) return super.dispatchKeyEvent(e)

        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (down && e.repeatCount == 0) {
                    web.evaluateJavascript(
                        "(function(){var v=document.querySelector('video');if(v){v.paused?v.play():v.pause()}})()", null)
                }
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                if (!down) { if (tvMode) toggleTvPointer() else focusUrlBar() }
                return true
            }
        }
        if (tvMode && !tvPointer) {
            if (down) cursor.hide()
            return super.dispatchKeyEvent(e)
        }

        when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (down) {
                    if (e.repeatCount == 0) {
                        if (held.isEmpty()) holdStart = SystemClock.uptimeMillis()
                        held += code
                        step(code, 10 * dp)
                        startLoop()
                    }
                } else {
                    held -= code
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (down && e.repeatCount == 0) {
                    if (!cursor.visible) { cursor.show(); resetCursorTimer(); return true }
                    touch(MotionEvent.ACTION_DOWN)
                } else if (!down && touchDown) {
                    touch(MotionEvent.ACTION_UP)
                }
                return true
            }
        }
        return super.dispatchKeyEvent(e)
    }

    private fun onBack(long: Boolean) {
        when {
            urlBar.hasFocus() -> {
                hideKeyboard()
                if (offline.showing) offline.focus() else web.requestFocus()
                if (tvMode) bar.visibility = View.GONE
            }
            offline.showing -> {   // always leaves the message, also in YouTube's TV layout
                loadFailed = false
                hideOffline()
                if (web.canGoBack()) web.goBack() else finish()
            }
            customView != null -> exitFullscreen()
            long -> if (tvMode) showStart() else finish()
            tvMode -> {   // YouTube's TV layout uses Escape as its own Back button
                web.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE))
                web.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE))
            }
            else -> goBack()
        }
    }

    private fun goBack() {
        if (web.canGoBack()) web.goBack() else if (web.url != START_URL) showStart() else finish()
    }

    private fun toggleTvPointer() {
        if (offline.showing) return
        tvPointer = !tvPointer
        held.clear()
        if (tvPointer) { cursor.show(); hover() } else cursor.hide()
        resetCursorTimer()
        toast(if (tvPointer) "Pointer on: arrows move it, OK clicks. Menu turns it off" else "Pointer off: arrows move in YouTube")
    }

    private fun focusUrlBar() {
        if (tvMode) return
        urlBar.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(urlBar, 0)
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken, 0)
        urlBar.clearFocus()
    }

    private fun startLoop() {
        if (looping) return
        looping = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (held.isEmpty()) { looping = false; flushScroll(); return }
            val t = SystemClock.uptimeMillis() - holdStart
            if (t > 160) {
                val speed = (3f + min((t - 160) / 900f, 1f) * 15f) * dp
                for (k in held) step(k, speed)
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun step(key: Int, amount: Float) {
        when (key) {
            KeyEvent.KEYCODE_DPAD_LEFT -> moveCursor(-amount, 0f)
            KeyEvent.KEYCODE_DPAD_RIGHT -> moveCursor(amount, 0f)
            KeyEvent.KEYCODE_DPAD_UP -> moveCursor(0f, -amount)
            KeyEvent.KEYCODE_DPAD_DOWN -> moveCursor(0f, amount)
        }
    }

    /** Moves the cursor; pushing against a screen edge scrolls the page instead. */
    private fun moveCursor(dx: Float, dy: Float) {
        cursor.show()
        resetCursorTimer()
        val w = root.width.toFloat()
        val h = root.height.toFloat()
        val nx = (cursor.cx + dx).coerceIn(0f, w - 1)
        val ny = (cursor.cy + dy).coerceIn(0f, h - 1)
        val overX = cursor.cx + dx - nx
        val overY = cursor.cy + dy - ny
        cursor.moveTo(nx, ny)
        if (touchDown) touch(MotionEvent.ACTION_MOVE) else if (tvMode) hover()
        if (overX != 0f || overY != 0f) scroll(overX * 2.5f, overY * 2.5f)
    }

    /** Tells the page where the pointer is, like a real mouse. */
    private fun hover() = mouse(MotionEvent.ACTION_HOVER_MOVE)

    private fun mouse(action: Int, wheelX: Float = 0f, wheelY: Float = 0f) {
        val now = SystemClock.uptimeMillis()
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val at = MotionEvent.PointerCoords().apply {
            x = cursor.cx; y = cursor.cy
            setAxisValue(MotionEvent.AXIS_HSCROLL, wheelX); setAxisValue(MotionEvent.AXIS_VSCROLL, wheelY)
        }
        val ev = MotionEvent.obtain(now, now, action, 1, arrayOf(props), arrayOf(at), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        root.dispatchGenericMotionEvent(ev)
        ev.recycle()
    }

    private fun scroll(dx: Float, dy: Float) {
        pendingScrollX += dx
        pendingScrollY += dy
        if (!scrollQueued) { scrollQueued = true; handler.postDelayed(flushScrollRunnable, 40) }
    }

    private var scrollQueued = false
    private val flushScrollRunnable = Runnable { scrollQueued = false; flushScroll() }

    private fun flushScroll() {
        if (pendingScrollX == 0f && pendingScrollY == 0f) return
        if (tvMode) {   // nothing to scroll there: YouTube moves its rows itself when the wheel turns
            mouse(MotionEvent.ACTION_SCROLL, pendingScrollX / (64 * dp), -pendingScrollY / (64 * dp))
            pendingScrollX = 0f; pendingScrollY = 0f
            return
        }
        val webTop = web.top + (web.parent as View).top
        val x = (cursor.cx / dp).toInt()
        val y = ((cursor.cy - webTop).coerceAtLeast(0f) / dp).toInt()
        val dx = (pendingScrollX / dp).toInt()
        val dy = (pendingScrollY / dp).toInt()
        pendingScrollX = 0f; pendingScrollY = 0f
        web.evaluateJavascript("(function(x,y,dx,dy){var e=document.elementFromPoint(x,y);" +
            "while(e&&e!==document.body&&e!==document.documentElement){var s=getComputedStyle(e);" +
            "if((dy&&e.scrollHeight>e.clientHeight+1&&/(auto|scroll)/.test(s.overflowY))||" +
            "(dx&&e.scrollWidth>e.clientWidth+1&&/(auto|scroll)/.test(s.overflowX))){e.scrollBy(dx,dy);return}" +
            "e=e.parentElement}window.scrollBy(dx,dy)})($x,$y,$dx,$dy)", null)
    }

    /** Sends a finger touch at the cursor to the whole window (page and top bar). */
    private fun touch(action: Int) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) { touchDownTime = now; touchDown = true }
        if (action == MotionEvent.ACTION_UP) touchDown = false
        cursor.pressedLook(touchDown)
        val ev = MotionEvent.obtain(touchDownTime, now, action, cursor.cx, cursor.cy, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        root.dispatchTouchEvent(ev)
        ev.recycle()
        resetCursorTimer()
    }

    private fun tap() {
        touch(MotionEvent.ACTION_DOWN)
        handler.postDelayed({ touch(MotionEvent.ACTION_UP) }, 60)
    }

    private val hideCursor = Runnable { if (!touchDown && customView == null) cursor.hide() }
    private val hideCursorFullscreen = Runnable { cursor.hide() }

    private fun resetCursorTimer() {
        handler.removeCallbacks(hideCursor)
        handler.removeCallbacks(hideCursorFullscreen)
        handler.postDelayed(if (customView != null) hideCursorFullscreen else hideCursor,
            if (customView != null) 2500 else 8000)
    }

    // ------------------------------------------------------------------ phone / laptop remote

    private val cmdReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.getStringExtra("cmd")) {
                "move" -> if (question == null) if (!offline.showing) moveCursor(i.getFloatExtra("dx", 0f) * dp, i.getFloatExtra("dy", 0f) * dp)
                "click" -> if (question != null) toast("Use the arrows and OK") else if (!offline.showing && (!tvMode || tvPointer || cursor.visible)) { cursor.show(); tap() } else key("ok")
                "scroll" -> scrollDirect(i.getFloatExtra("dx", 0f) * dp, i.getFloatExtra("dy", 0f) * dp)
                "key" -> key(i.getStringExtra("key") ?: "")
                "text" -> typeText(i.getStringExtra("text") ?: "", i.getBooleanExtra("enter", false), i.getBooleanExtra("append", false))
                "url" -> go(BrowserLink.fixUrl(i.getStringExtra("url") ?: ""))
                "forward" -> if (web.canGoForward()) { loadFailed = false; web.goForward() }
                "reload" -> if (offline.showing) offline.tryAgain() else web.reload()
                "start" -> showStart()
                "close" -> finish()
                "focusurl" -> selectAddressBar()
            }
        }
    }

    private fun scrollDirect(dx: Float, dy: Float) {
        pendingScrollX += dx; pendingScrollY += dy
        flushScroll()
    }

    /** Remote arrow/OK/Back: TV mode sends real keys to the page (unless the pointer is on), otherwise they move the cursor. */
    private fun key(k: String) {
        question?.let { answer(it, k); return }
        if (k == "back") { onBack(false); return }
        if (offline.showing && !urlBar.hasFocus()) { offline.key(k); return }
        if ((tvMode && !tvPointer) || urlBar.hasFocus()) {
            if (tvMode) cursor.hide()
            val code = when (k) {
                "up" -> KeyEvent.KEYCODE_DPAD_UP; "down" -> KeyEvent.KEYCODE_DPAD_DOWN
                "left" -> KeyEvent.KEYCODE_DPAD_LEFT; "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
                "ok" -> KeyEvent.KEYCODE_ENTER; else -> return
            }
            val target: View = if (urlBar.hasFocus()) urlBar else web
            target.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            target.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            return
        }
        val n = 40 * dp
        when (k) {
            "up" -> moveCursor(0f, -n); "down" -> moveCursor(0f, n)
            "left" -> moveCursor(-n, 0f); "right" -> moveCursor(n, 0f)
            "ok" -> { cursor.show(); tap() }
        }
    }

    /** Phone "Address bar" button: put the cursor in the address bar so typed text goes there. */
    private fun selectAddressBar() {
        bar.visibility = View.VISIBLE
        urlBar.requestFocus()
        urlBar.selectAll()
        toast("Address bar selected: type on the phone")
    }

    /**
     * Text from the phone, in this order:
     *  1. the address bar, if it is selected (Enter opens the link or searches);
     *  2. the text box selected on the page (also inside same-site frames);
     *  3. key presses, for pages with their own keyboard handling (YouTube TV layout, other-site frames);
     *  4. nothing selected on a normal page: open it as a link / search.
     */
    private fun typeText(t: String, enter: Boolean, append: Boolean = false) {
        if (urlBar.hasFocus()) {
            if (append) urlBar.append(t) else if (t.isNotEmpty()) urlBar.setText(t)
            urlBar.setSelection(urlBar.text.length)
            if (enter) {
                val target = urlBar.text.toString().trim()
                hideKeyboard(); web.requestFocus()
                if (tvMode) bar.visibility = View.GONE
                if (target.isNotEmpty()) go(BrowserLink.fixUrl(target))
            }
            return
        }
        val js = "(function(t,a){var e=document.activeElement;" +
            "while(e&&e.tagName==='IFRAME'){try{e=e.contentDocument.activeElement}catch(x){return 'keys'}}" +
            "if(!e||e.tagName==='BODY'||e.tagName==='HTML')return 'none';" +
            "var d=e.ownerDocument;" +
            "if(e.isContentEditable){if(!a){d.execCommand('selectAll',false,null)}if(t)d.execCommand('insertText',false,t);return 'set'}" +
            "if(e.tagName==='INPUT'||e.tagName==='TEXTAREA'){if(a)t=e.value+t;" +
            "var p=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e),'value');if(p&&p.set)p.set.call(e,t);else e.value=t;" +
            "e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));return 'set'}" +
            "return 'none'})(" + JSONObject.quote(t) + "," + append + ")"
        web.requestFocus()
        web.evaluateJavascript(js) { r ->
            when (r.trim('"')) {
                "set" -> if (enter) pressEnter()
                "keys" -> { typeKeys(t); if (enter) pressEnter() }
                else -> when {
                    tvMode -> { typeKeys(t); if (enter) pressEnter() }
                    t.isNotBlank() && !append -> go(BrowserLink.fixUrl(t))
                    enter -> pressEnter()
                    else -> toast("Select a text box first (move the cursor to it and tap)")
                }
            }
        }
    }

    private fun pressEnter() {
        web.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        web.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
    }

    /** Types like a real keyboard, for pages that listen to keys instead of a text box. */
    private fun typeKeys(t: String) {
        if (t.isEmpty()) return
        val map = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD)
        val events = map.getEvents(t.toCharArray())
        if (events != null) { for (ev in events) web.dispatchKeyEvent(ev); return }
        for (c in t) map.getEvents(charArrayOf(c))?.forEach { web.dispatchKeyEvent(it) }
    }

    // ------------------------------------------------------------------ memory guard

    private var warned = false

    private val memCheck = object : Runnable {
        override fun run() {
            val mb = memAvailableMb()
            if (mb in 1 until STOP_MB) {
                Log.w(TAG, "Memory low ($mb MB): stopping page")
                exitFullscreen()
                web.stopLoading()
                web.loadUrl("about:blank")
                web.clearCache(false)
                showMessage("This page was stopped because the TV was running out of memory ($mb MB free). " +
                    "Try the YouTube TV layout or a lighter page.")
            } else if (mb in 1 until WARN_MB && !warned) {
                warned = true
                toast("TV memory is low ($mb MB free)")
            } else if (mb > WARN_MB + 40) {
                warned = false
            }
            handler.postDelayed(this, if (mb in 1 until 160) 400 else 1500)
        }
    }

    private fun memAvailableMb(): Int = try {
        File("/proc/meminfo").useLines { lines ->
            lines.first { it.startsWith("MemAvailable:") }.filter { it.isDigit() }.toInt() / 1024
        }
    } catch (_: Exception) { -1 }

    /** Keep the screensaver away while a video is playing. */
    private val playCheck = object : Runnable {
        override fun run() {
            web.evaluateJavascript(
                "(function(){var v=document.querySelectorAll('video');for(var i=0;i<v.length;i++)" +
                    "if(!v[i].paused&&!v[i].ended)return true;return false})()") { r ->
                if (r == "true" || customView != null) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            handler.postDelayed(this, 10_000)
        }
    }

    // ------------------------------------------------------------------ misc

    private var question: android.app.AlertDialog? = null

    /** A page can start a download by itself, so ask every time. */
    private fun askDownload(url: String, ua: String, cd: String?, mime: String?, length: Long) {
        if (question != null || isFinishing) return
        if (!WebUrl.ok(url)) { toast("This page can't download that"); return }
        val name = URLUtil.guessFileName(url, cd, mime)
        val size = if (length > 0) " (${Files.sizeText(length)})" else ""
        val app = if (name.endsWith(".apk", ignoreCase = true)) "\n\nThis is an app. Only continue if you trust this site." else ""
        question = android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Download this file?")
            .setMessage("$name$size\nfrom ${Uri.parse(url).host}$app")
            .setPositiveButton("Download") { _, _ -> download(url, ua, name) }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { question = null }
            .show()
            .also { it.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).requestFocus() }
    }

    /** Keys from the phone, while [question] is on the screen. */
    private fun answer(d: android.app.AlertDialog, k: String) {
        val yes = d.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        val no = d.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)
        when (k) {
            "back" -> d.dismiss()
            "ok" -> (if (yes.isFocused) yes else no).performClick()
            else -> (if (yes.isFocused) no else yes).requestFocus()
        }
    }

    private fun download(url: String, ua: String, name: String) {
        try {
            val req = DownloadManager.Request(Uri.parse(url))
                .addRequestHeader("User-Agent", ua)
                .addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url) ?: "")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Orbit/$name")
            getSystemService(DownloadManager::class.java).enqueue(req)
            toast("Downloading $name to Downloads/Orbit")
        } catch (e: Exception) {
            toast("Can't download: ${e.message}")
        }
    }

    private fun showMessage(msg: String) {
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Page stopped")
            .setMessage(msg)
            .setPositiveButton("OK") { _, _ -> showStart() }
            .show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    companion object {
        private const val TAG = "OrbitBrowser"
        const val START_URL = "orbit://start"
        private const val RESTORE_MS = 2L * 3600 * 1000
        private const val LONG_PRESS_MS = 600
        /** Below this much free memory the page is stopped (Firefox crashed the TV at ~38 MB). */
        private const val STOP_MB = 75
        private const val WARN_MB = 120
        /** YouTube only serves its TV layout (youtube.com/tv) to TV browsers. */
        private const val TV_UA = "Mozilla/5.0 (SMART-TV; Linux; Tizen 6.0) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) SamsungBrowser/4.0 Chrome/76.0.3809.146 TV Safari/537.36"
    }
}

/** The mouse pointer drawn over the page. Never takes touches or focus. */
class CursorView(ctx: Context) : View(ctx) {
    var cx = -1f; private set
    var cy = -1f; private set
    var visible = true; private set
    private var down = false
    private val d = ctx.resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val pressedFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD0D0D0.toInt() }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.4f * d; color = Color.BLACK
        strokeJoin = Paint.Join.ROUND
    }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000 }

    /** The classic laptop arrow, tip at (0,0), in units of [unit]. */
    private val arrow = android.graphics.Path().apply {
        moveTo(0f, 0f); lineTo(0f, 17f); lineTo(4f, 13f); lineTo(7f, 19.5f)
        lineTo(9.6f, 18.4f); lineTo(6.7f, 12f); lineTo(12f, 12f); close()
    }

    init {
        isFocusable = false
        isClickable = false
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (cx < 0) { cx = w / 2f; cy = h / 2f }
    }

    fun moveTo(x: Float, y: Float) { cx = x; cy = y; invalidate() }
    fun show() { if (!visible) { visible = true; invalidate() } }
    fun hide() { if (visible) { visible = false; invalidate() } }
    fun pressedLook(p: Boolean) { down = p; invalidate() }

    override fun onDraw(c: Canvas) {
        if (!visible || cx < 0) return
        // Sized for viewing from the sofa; a bit smaller while "clicking", like a pressed button.
        val unit = (if (down) 1.15f else 1.3f) * d
        c.save()
        c.translate(cx + 1.5f * d, cy + 2f * d); c.scale(unit, unit); c.drawPath(arrow, shadow)
        c.restore()
        c.save()
        c.translate(cx, cy); c.scale(unit, unit)
        outline.strokeWidth = 1.4f * d / unit
        c.drawPath(arrow, if (down) pressedFill else fill)
        c.drawPath(arrow, outline)
        c.restore()
    }
}
