package dev.orbit.launcher

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.Date

class HomeActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var favAdapter: BigTileAdapter
    private lateinit var gridAdapter: AppAdapter
    private var allApps: List<AppEntry> = emptyList()
    private var liveSources: List<Source> = emptyList()

    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (!hasWindowFocus()) return
            updateClock()
            refreshSources(announce = true)   // once a minute, in case a USB drive came without a word
        }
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
    private var liveIds: Set<String>? = null
    private lateinit var scanner: InputScanner

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)
        prefs = Prefs(this)

        clock = findViewById(R.id.clock)
        date = findViewById(R.id.date)
        findViewById<TextView>(R.id.connect).setOnClickListener { showConnectScreen() }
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

        favAdapter = BigTileAdapter(::open, { showOptions(it, isFavourite = true) }, ::openSource)
        gridAdapter = AppAdapter(::open) { showOptions(it, isFavourite = false) }

        findViewById<RecyclerView>(R.id.favourites).apply {
            layoutManager = object : LinearLayoutManager(this@HomeActivity, HORIZONTAL, false) {
                // Also draw the tile that peeks in at the screen edge, so it's clear the row goes on.
                override fun calculateExtraLayoutSpace(state: RecyclerView.State, extra: IntArray) {
                    extra[0] = paddingStart
                    extra[1] = paddingEnd
                }
            }
            adapter = favAdapter
            itemAnimator = null
        }
        findViewById<RecyclerView>(R.id.grid).apply {
            layoutManager = GridLayoutManager(this@HomeActivity, 6)
            adapter = gridAdapter
            itemAnimator = null
            // Rows scrolled away must not draw over the title and favourites above.
            addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ -> v.clipBounds = Rect(0, 0, r - l, b - t) }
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

    /** The Home button was pressed: start at the first favourite again. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startAtFirst = true
        if (hasWindowFocus()) focusFirst()
    }

    private var startAtFirst = true

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && (startAtFirst || currentFocus == null)) focusFirst()
    }

    /** Without this Android picks the first button in the top bar (Inputs), or nothing at all. */
    private fun focusFirst() {
        startAtFirst = false
        val row = findViewById<RecyclerView>(R.id.favourites)
        row.scrollToPosition(0)
        row.postOnAnimation { row.post {   // after the tiles are laid out
            row.findViewHolderForAdapterPosition(0)?.itemView?.requestFocusFromTouch()
        } }
    }

    override fun onResume() {
        super.onResume()
        updateClock()
        applyLists()   // picks up hide/unhide done in Settings (no icon reload)
        refreshSources(announce = true)   // afterwards the receivers above say when something changes
        val since = android.os.SystemClock.elapsedRealtime() - InputDetect.lastScan
        if (InputDetect.lastScan == 0L || since > InputScanner.AUTO_INTERVAL_MS) {
            // Give the screen a moment to settle, then check inputs quietly.
            handler.postDelayed(autoScan, 2000)
        }
    }

    private val autoScan = Runnable { scanner.scan { refreshSources(announce = true) } }

    override fun onPause() {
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
        val favs = prefs.favourites.mapNotNull { byPkg[it] }
        // Connected inputs go last, so nothing moves under the highlight when one appears.
        favAdapter.items = favs.map { BigTile(it, null) } + liveSources.map { BigTile(null, it) }
        val shown = favs.map { it.pkg }.toSet()
        gridAdapter.items = allApps.filter { it.pkg !in prefs.hidden && it.pkg !in shown }
    }

    /** Update the connected inputs in the big row; with [announce], toast newly plugged-in sources. */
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

        liveSources = live
        applyLists()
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
        if (!isFavourite) actions += "Hide this app" to {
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

    private fun showConnectScreen() {
        if (!prefs.remoteEnabled) {
            Toast.makeText(this, "Phone remote is off. Turn it on in Settings.", Toast.LENGTH_LONG).show()
            return
        }
        startActivity(Intent(this, PairActivity::class.java))
    }
}
