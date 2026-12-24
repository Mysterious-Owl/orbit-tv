package dev.orbit.launcher

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.util.Date

class HomeActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var favAdapter: AppAdapter
    private lateinit var gridAdapter: AppAdapter
    private var allApps: List<AppEntry> = emptyList()

    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = updateClock()
    }
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = reloadApps()
    }
    private val mediaReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = refreshSources(announce = true)
    }
    private val tvInputCallback = object : android.media.tv.TvInputManager.TvInputCallback() {
        override fun onInputStateChanged(inputId: String, state: Int) = refreshSources(announce = true)
        override fun onInputAdded(inputId: String) = refreshSources()
        override fun onInputRemoved(inputId: String) = refreshSources()
    }
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            refreshSources(announce = true)
            handler.postDelayed(this, 5000)
        }
    }
    private var liveIds: Set<String>? = null
    private lateinit var scanner: InputScanner

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)
        prefs = Prefs(this)

        clock = findViewById(R.id.clock)
        date = findViewById(R.id.date)
        findViewById<TextView>(R.id.connect).setOnClickListener { showConnectDialog() }
        scanner = InputScanner(this, findViewById(R.id.scanHost))
        findViewById<TextView>(R.id.inputs).setOnClickListener {
            if (scanner.running) {
                Toast.makeText(this, "Still checking inputs...", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Checking which inputs have a signal...", Toast.LENGTH_SHORT).show()
                scanner.scan { refreshSources(announce = true); showInputsDialog() }
            }
        }
        findViewById<TextView>(R.id.settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        val dp = resources.displayMetrics.density
        favAdapter = AppAdapter((104 * dp).toInt(), ::open) { app, _ -> showOptions(app, isFavourite = true) }
        gridAdapter = AppAdapter(null, ::open) { app, _ -> showOptions(app, isFavourite = false) }

        findViewById<RecyclerView>(R.id.favourites).apply {
            layoutManager = LinearLayoutManager(this@HomeActivity, RecyclerView.HORIZONTAL, false)
            adapter = favAdapter
            itemAnimator = null
        }
        findViewById<RecyclerView>(R.id.grid).apply {
            layoutManager = GridLayoutManager(this@HomeActivity, 8)
            adapter = gridAdapter
            itemAnimator = null
        }

        registerReceiver(timeReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        })
        registerReceiver(packageReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })
        registerReceiver(mediaReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        })
        getSystemService(android.media.tv.TvInputManager::class.java)?.registerCallback(tvInputCallback, handler)

        if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
        RemoteService.syncWithPrefs(this)
        reloadApps()
    }

    override fun onResume() {
        super.onResume()
        updateClock()
        applyLists()   // picks up hide/unhide done in Settings (no icon reload)
        handler.post(poll)
        val since = android.os.SystemClock.elapsedRealtime() - InputDetect.lastScan
        if (InputDetect.lastScan == 0L || since > InputScanner.AUTO_INTERVAL_MS) {
            // Give the screen a moment to settle, then check inputs quietly.
            handler.postDelayed(autoScan, 2000)
        }
    }

    private val autoScan = Runnable { scanner.scan { refreshSources(announce = true) } }

    override fun onPause() {
        handler.removeCallbacks(poll)
        handler.removeCallbacks(autoScan)
        scanner.cancel()
        super.onPause()
    }

    override fun onDestroy() {
        unregisterReceiver(timeReceiver)
        unregisterReceiver(packageReceiver)
        unregisterReceiver(mediaReceiver)
        getSystemService(android.media.tv.TvInputManager::class.java)?.unregisterCallback(tvInputCallback)
        super.onDestroy()
    }

    @Deprecated("Home screen: Back does nothing")
    override fun onBackPressed() { /* stay on home */ }

    private fun updateClock() {
        val now = Date()
        val pattern = if (prefs.use24h) "HH:mm" else "h:mm"
        clock.text = DateFormat.format(pattern, now)
        date.text = DateFormat.format("EEEE, d MMMM", now)
    }

    private fun reloadApps() {
        allApps = Apps.load(this)
        applyLists()
    }

    private fun applyLists() {
        val byPkg = allApps.associateBy { it.pkg }
        favAdapter.items = prefs.favourites.mapNotNull { byPkg[it] }
        gridAdapter.items = allApps.filter { it.pkg !in prefs.hidden }
    }

    /** Rebuild the Sources row; with [announce], toast newly plugged-in sources. */
    private fun refreshSources(announce: Boolean = false) {
        val live = Sources.live(this)
        val ids = live.map { it.id }.toSet()
        val before = liveIds
        liveIds = ids
        if (announce && before != null) {
            live.filter { it.id !in before }.forEach {
                Toast.makeText(this, "${it.label} connected", Toast.LENGTH_SHORT).show()
            }
        }
        if (before == ids) return   // nothing changed: keep focus where it is

        val row = findViewById<LinearLayout>(R.id.sources)
        val label = findViewById<TextView>(R.id.sourcesLabel)
        row.removeAllViews()
        val dp = resources.displayMetrics.density
        for (s in live) {
            row.addView(TextView(this).apply {
                text = "\u25CF  ${s.label}"
                textSize = 15f
                setTextColor(getColor(R.color.text))
                setBackgroundResource(R.drawable.tile_bg)
                setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (10 * dp).toInt())
                isFocusable = true
                isClickable = true
                setOnClickListener { openSource(s) }
                setOnFocusChangeListener { v, f ->
                    val sc = if (f) 1.06f else 1f
                    v.animate().scaleX(sc).scaleY(sc).setDuration(120).start()
                }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (10 * dp).toInt(); marginStart = (5 * dp).toInt() })
        }
        val vis = if (live.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        row.visibility = vis
        label.visibility = vis
    }

    private fun openSource(s: Source) {
        if (!Sources.open(this, s)) {
            Toast.makeText(this, "Can't open ${s.label}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showInputsDialog() {
        val all = Sources.list(this)
        val marks = InputDetect.available
        val names = all.map {
            when {
                it.kind == "usb" || (marks && it.live) -> "\u25CF  ${it.label}"
                marks -> "\u25CB  ${it.label}"
                else -> it.label
            }
        }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(if (marks) "Inputs  (\u25CF = connected)" else "Inputs")
            .setItems(names) { _, i -> openSource(all[i]) }
            .show()
    }

    private fun open(app: AppEntry) {
        try {
            startActivity(Apps.launchIntent(app))
        } catch (e: Exception) {
            Toast.makeText(this, "Can't open ${app.label}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showOptions(app: AppEntry, isFavourite: Boolean) {
        val favs = prefs.favourites.toMutableList()
        val inFavs = app.pkg in favs
        val actions = mutableListOf<Pair<String, () -> Unit>>()

        if (inFavs) {
            val i = favs.indexOf(app.pkg)
            if (isFavourite && i > 0) actions += "Move left" to {
                favs.removeAt(i); favs.add(i - 1, app.pkg); prefs.favourites = favs; applyLists()
            }
            if (isFavourite && i < favs.size - 1) actions += "Move right" to {
                favs.removeAt(i); favs.add(i + 1, app.pkg); prefs.favourites = favs; applyLists()
            }
            actions += "Remove from favourites" to {
                favs.remove(app.pkg); prefs.favourites = favs; applyLists()
            }
        } else {
            actions += "Add to favourites" to {
                favs.add(app.pkg); prefs.favourites = favs; applyLists()
            }
        }
        if (!isFavourite) actions += "Hide from All apps" to {
            prefs.hidden = prefs.hidden + app.pkg; applyLists()
        }
        if (!Apps.isOwn(app.pkg)) actions += "App info" to {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.pkg}")))
        }
        if (!app.isSystem) actions += "Uninstall" to {
            startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.pkg}")))
        }

        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(app.label)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .show()
    }

    private fun showConnectDialog() {
        if (!prefs.remoteEnabled) {
            Toast.makeText(this, "Phone remote is off. Turn it on in Settings.", Toast.LENGTH_LONG).show()
            return
        }
        val url = Net.remoteUrl(this)
        if (url == null) {
            Toast.makeText(this, "The TV is not connected to a network", Toast.LENGTH_LONG).show()
            return
        }
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((24 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt(), (8 * dp).toInt())
        }
        box.addView(ImageView(this).apply {
            setImageBitmap(qr(url, (220 * dp).toInt()))
        })
        box.addView(TextView(this).apply {
            text = "Scan with your phone camera\n(phone must be on the same Wi-Fi)\n\n" +
                url.substringBefore("?") + "\nPIN: ${prefs.pin}"
            gravity = Gravity.CENTER
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(0, (12 * dp).toInt(), 0, 0)
        })
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Connect your phone")
            .setView(box)
            .setPositiveButton("Done", null)
            .show()
    }

    private fun qr(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val px = IntArray(size * size) { i -> if (m[i % size, i / size]) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.RGB_565)
    }
}
