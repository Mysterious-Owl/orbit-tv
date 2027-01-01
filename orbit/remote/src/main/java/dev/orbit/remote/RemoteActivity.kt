package dev.orbit.remote

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import dev.orbit.shared.Proof
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The remote itself: the TV's own remote page (Remote, Touchpad, Screen, Apps,
 * Files, System), shown full screen, plus what only an app can do:
 * phone volume buttons control the TV, file picking/downloads, and the
 * notification remote.
 */
class RemoteActivity : Activity() {

    private lateinit var web: WebView
    private lateinit var errorBox: LinearLayout
    private lateinit var errorText: TextView
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tv = TvStore.current(this)
        if (tv == null) { ConnectActivity.choose(this); finish(); return }

        val root = FrameLayout(this)
        web = WebView(this).apply {
            setBackgroundColor(getColor(R.color.bg))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true
            addJavascriptInterface(Bridge(), "OrbitApp")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                    // Stay on the TV's page; anything else opens in the phone's browser.
                    val here = link
                    if (here != null && req.url.toString().startsWith(here.base + "/")) return false
                    if (req.url.scheme == "http" || req.url.scheme == "https") try { startActivity(Intent(Intent.ACTION_VIEW, req.url)) } catch (_: Exception) {}
                    return true
                }
                /** No authority knows the TV's certificate. It is the right one, or the page does not open. */
                override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                    val here = link
                    val shown = SslCertificate.saveState(error.certificate)?.getByteArray("x509-certificate")
                    if (here != null && shown != null && error.url.startsWith(here.base + "/") && Proof.same(Proof.sha256(shown), here.pin.cert)) handler.proceed()
                    else {
                        handler.cancel()
                        if (here != null && error.url.startsWith(here.base + "/")) {
                            TvStore.unlink(this@RemoteActivity, here.host)
                            showError("This is not the TV this phone is paired with.\nTap Try again.")
                        }
                    }
                }
                override fun onReceivedError(view: WebView, req: WebResourceRequest, err: WebResourceError) {
                    if (req.isForMainFrame) showError(silent())
                }
                override fun onPageFinished(view: WebView, url: String) {
                    if (errorBox.visibility != View.VISIBLE) web.visibility = View.VISIBLE
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                    fileCallback?.onReceiveValue(null)
                    fileCallback = cb
                    val pick = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    return try { startActivityForResult(Intent.createChooser(pick, "Send to TV"), PICK); true }
                    catch (_: Exception) { fileCallback = null; false }
                }
            }
            setDownloadListener { url, _, cd, mime, _ -> download(url, cd, mime) }
        }
        root.addView(web)

        errorText = TextView(this).apply { setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER }
        errorBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(48, 48, 48, 48)
            addView(errorText)
            // Also finds the TV again when the router gave it a new address.
            addView(action("Try again") { startActivity(Intent(this@RemoteActivity, ConnectActivity::class.java)); finish() })
            addView(action("Choose another TV") { ConnectActivity.choose(this@RemoteActivity); finish() })
        }
        root.addView(errorBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        load()
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkWatch)
        watching = true

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            && QuickRemote.enabled(this)) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFY)
        }
        if (QuickRemote.enabled(this)) QuickRemote.show(this)
    }

    /** The TV has proved who it is, so its page may have this phone's token. */
    @Volatile private var trusted = false
    /** Where the page comes from, encrypted. */
    @Volatile private var link: TvLink? = null
    private var network: Network? = null
    private var visible = false
    private var stale = false   // the network changed while the app was in the background
    private var watching = false

    /** Another network can have another device at the TV's address: check again before the page goes on. */
    private val networkWatch = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) = runOnUiThread {
            val changed = network != null && network != n
            network = n
            if (changed && !isDestroyed) { if (visible) load() else stale = true }
        }
    }

    private var loads = 0

    private fun load() {
        val tv = TvStore.current(this)
        if (tv == null) { ConnectActivity.choose(this); finish(); return }
        val turn = ++loads
        trusted = false
        stale = false
        errorBox.visibility = View.GONE
        web.visibility = View.INVISIBLE
        web.loadUrl("about:blank")
        Thread {
            val state = TvApi.check(this, tv)
            runOnUiThread {
                if (isDestroyed || turn != loads) return@runOnUiThread
                when (state) {
                    TvState.OK -> {
                        link = TvStore.link(this, tv.host)
                        trusted = true
                        web.visibility = View.VISIBLE
                        web.clearSslPreferences()
                        web.loadUrl("${link?.base}/")
                    }
                    TvState.SILENT -> showError(silent())
                    TvState.TOO_OLD -> showError(TvApi.tooOld(tv))
                    TvState.STRANGER -> showError("${tv.name} does not know this phone.\nTap Try again to pair.")
                }
            }
        }.start()
    }

    private fun silent() = TvStore.current(this).let { "Can't reach ${it?.name} (${it?.host}).\nIs the TV on and on the same Wi-Fi?" }

    private fun showError(msg: String) {
        errorText.text = msg
        web.visibility = View.INVISIBLE
        errorBox.visibility = View.VISIBLE
    }

    private fun action(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 16f
        setTextColor(getColor(R.color.accent))
        gravity = Gravity.CENTER
        setPadding(24, 36, 24, 12)
        setOnClickListener { onClick() }
    }

    /** Reopened from Connect (singleTask): load again so a TV update or a new pairing shows up. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        load()
    }

    override fun onResume() {
        super.onResume()
        visible = true
        if (::web.isInitialized) { web.onResume(); if (stale) load() }
    }

    override fun onPause() {
        visible = false
        if (::web.isInitialized) web.onPause()   // stops the screen view and page timers while the app is in the background
        super.onPause()
    }

    override fun onDestroy() {
        if (watching) getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkWatch)
        if (::web.isInitialized) web.destroy()
        keys.shutdown()
        super.onDestroy()
    }

    private val keys = Executors.newSingleThreadExecutor()
    private val sending = AtomicBoolean()

    /** Phone volume buttons change the TV's volume while the remote is open. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val key = when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> "volup"
            KeyEvent.KEYCODE_VOLUME_DOWN -> "voldown"
            else -> return super.onKeyDown(keyCode, event)
        }
        // Held down, the button repeats faster than the TV answers: never let keys pile up.
        if (sending.compareAndSet(false, true)) keys.execute { try { TvApi.post(this, "/api/key?key=$key") } finally { sending.set(false) } }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) true
        else super.onKeyUp(keyCode, event)

    @Deprecated("Back leaves the remote")
    override fun onBackPressed() {
        // The page closes its own layers first (file sheet, landscape screen view).
        web.evaluateJavascript("(function(){if(window.orbitBack)return orbitBack();var s=document.getElementById('sheet');" +
            "if(s&&s.style.display==='flex'){s.style.display='none';return true}return false})()") { r ->
            if (r != "true") moveTaskToBack(true)
        }
    }

    @Deprecated("Activity result for the file picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == CAPTURE) {
            if (resultCode == RESULT_OK && data != null) {
                startForegroundService(Intent(this, ScreenShareService::class.java)
                    .putExtra("code", resultCode).putExtra("data", data).putExtra("audio", shareAudio))
            } else {
                ScreenShareService.message = "Screen sharing was cancelled"
            }
            return
        }
        if (requestCode != PICK) return super.onActivityResult(requestCode, resultCode, data)
        val uris = mutableListOf<Uri>()
        if (resultCode == RESULT_OK && data != null) {
            data.clipData?.let { c -> for (i in 0 until c.itemCount) uris += c.getItemAt(i).uri }
            if (uris.isEmpty()) data.data?.let { uris += it }
        }
        fileCallback?.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
        fileCallback = null
    }

    /** "Download to this device" in the Files tab. Only from the TV. */
    private fun download(url: String, cd: String?, mime: String?) {
        val base = link?.base ?: return
        if (!url.startsWith("$base/api/")) return
        // The TV sends the name as filename*=UTF-8''..., which guessFileName doesn't know.
        val name = cd?.substringAfter("filename*=UTF-8''", "")?.let { Uri.decode(it) }
            ?.replace(Regex("[/\\\\:*?\"<>|\\p{Cntrl}]"), "_")?.trim('.', ' ')?.take(200)?.ifEmpty { null }
            ?: URLUtil.guessFileName(url, cd, mime)
        DownloadService.start(this, url.removePrefix(base), name, mime)
        Toast.makeText(this, "Downloading $name", Toast.LENGTH_SHORT).show()
    }

    /** Small API the remote page uses when it runs inside this app (window.OrbitApp). */
    inner class Bridge {
        @JavascriptInterface fun isApp() = true

        @JavascriptInterface fun switchTv() = runOnUiThread {
            ConnectActivity.choose(this@RemoteActivity); finish()
        }

        /** System tab "Forget this TV". */
        @JavascriptInterface fun forgetTv() = runOnUiThread {
            TvStore.forget(this@RemoteActivity)
            QuickRemote.hide(this@RemoteActivity)
            ConnectActivity.choose(this@RemoteActivity); finish()
        }

        /** This phone's token, for the TV's own page only. */
        @JavascriptInterface fun token(): String {
            val tv = TvStore.current(this@RemoteActivity) ?: return ""
            return if (trusted) TvStore.token(this@RemoteActivity, tv.host).orEmpty() else ""
        }

        /** The TV refused the token (this phone was removed there): pair again. */
        @JavascriptInterface fun refused() = runOnUiThread {
            if (!trusted) return@runOnUiThread
            trusted = false
            TvStore.current(this@RemoteActivity)?.let { TvStore.rejected(this@RemoteActivity, it.host, TvStore.token(this@RemoteActivity, it.host)) }
            startActivity(Intent(this@RemoteActivity, ConnectActivity::class.java)); finish()
        }

        /** Screen tab "Landscape": turn the phone sideways and hide the status / navigation bars. */
        @JavascriptInterface fun setLandscape(on: Boolean) = runOnUiThread {
            requestedOrientation = if (on) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            if (Build.VERSION.SDK_INT >= 30) {
                val c = window.insetsController ?: return@runOnUiThread
                val bars = android.view.WindowInsets.Type.systemBars()
                if (on) {
                    c.hide(bars)
                    c.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                } else c.show(bars)
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = if (on) (View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY) else 0
            }
        }

        /** Screen tab: share this phone's screen on the TV. */
        @JavascriptInterface fun startScreenShare(audio: Boolean) = runOnUiThread { startShare(audio) }
        @JavascriptInterface fun stopScreenShare() = ScreenShareService.stop(this@RemoteActivity)
        @JavascriptInterface fun screenShareState(): String = org.json.JSONObject()
            .put("state", ScreenShareService.state).put("message", ScreenShareService.message).toString()

        @JavascriptInterface fun notificationRemote(): Boolean = QuickRemote.enabled(this@RemoteActivity)

        @JavascriptInterface fun setNotificationRemote(on: Boolean) = runOnUiThread {
            QuickRemote.setEnabled(this@RemoteActivity, on)
            if (on && Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFY)
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == NOTIFY && QuickRemote.enabled(this)) QuickRemote.show(this)
        if (requestCode == AUDIO) askCapture()   // with or without sound, depending on the answer
    }

    // ------------------------------------------------------------------ screen sharing
    private var shareAudio = true

    private fun startShare(audio: Boolean) {
        shareAudio = audio
        if (audio && Build.VERSION.SDK_INT >= 29 &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), AUDIO)   // needed to capture app sound
            return
        }
        askCapture()
    }

    /** Android asks the user: "Start recording or casting with Orbit Remote?" */
    private fun askCapture() {
        val mpm = getSystemService(android.media.projection.MediaProjectionManager::class.java)
        try { startActivityForResult(mpm.createScreenCaptureIntent(), CAPTURE) }
        catch (e: Exception) { Toast.makeText(this, "Screen sharing is not available on this phone", Toast.LENGTH_LONG).show() }
    }

    companion object {
        private const val PICK = 1
        private const val NOTIFY = 2
        private const val CAPTURE = 3
        private const val AUDIO = 4
    }
}
