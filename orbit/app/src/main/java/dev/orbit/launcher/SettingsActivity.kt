package dev.orbit.launcher

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Simple list of settings rows, built in code (no XML needed). */
class SettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val dp = resources.displayMetrics.density
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((48 * dp).toInt(), (28 * dp).toInt(), (48 * dp).toInt(), (28 * dp).toInt())
        }
        setContentView(ScrollView(this).apply { addView(list) })
    }

    override fun onResume() {
        super.onResume()
        build()   // refresh values (e.g. after returning from Accessibility settings)
    }

    private fun build() {
        list.removeAllViews()
        val dp = resources.displayMetrics.density
        list.addView(TextView(this).apply {
            text = getString(R.string.settings)
            textSize = 26f
            setTextColor(getColor(R.color.text))
            setPadding((6 * dp).toInt(), 0, 0, (16 * dp).toInt())
        })

        row("Clock format", if (prefs.use24h) "24-hour" else "12-hour") {
            prefs.use24h = !prefs.use24h; build()
        }
        row("After power-on, show", if (prefs.bootToOrbit) "Orbit home" else "Live TV (Xiaomi default)") {
            prefs.bootToOrbit = !prefs.bootToOrbit; build()
        }
        row("Phone remote", if (prefs.remoteEnabled) "On" else "Off") {
            prefs.remoteEnabled = !prefs.remoteEnabled
            RemoteService.syncWithPrefs(this); build()
        }
        val accOn = OrbitAccessibilityService.instance != null
        row(
            "Remote control permission",
            if (accOn) "On" else "Off - needed for Back, arrows and typing. Open Accessibility settings"
        ) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        val agentText = when (Agent.state) {
            "connected" -> "Connected - remote can press keys in every app, close apps, Clear RAM, screen view"
            "waiting" -> "Waiting - accept \"Allow USB debugging\" on the TV (tick Always allow)"
            else -> "Not connected - select to connect. Needs wireless ADB on"
        }
        row("Orbit Agent", agentText) {
            Agent.connectAsync(this, waitMs = 120_000) { runOnUiThread { build() } }
            android.widget.Toast.makeText(this, "Connecting... accept the popup if it appears", android.widget.Toast.LENGTH_LONG).show()
        }
        row("Links sent from the phone open in", if (prefs.linksInBrowser) "Orbit Browser (YouTube links too)" else "The matching app (e.g. YouTube app)") {
            prefs.linksInBrowser = !prefs.linksInBrowser; build()
        }
        row("Phone remote PIN", prefs.pin + "  (select to make a new one)") {
            prefs.newPin(); build()
        }
        val hidden = prefs.hidden
        row("Hidden apps", if (hidden.isEmpty()) "None" else "${hidden.size} hidden - select to show again") {
            if (hidden.isNotEmpty()) unhideDialog()
        }
        row("Android settings", "Wi-Fi, picture, sound, apps") {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
        row("About", "Orbit ${packageManager.getPackageInfo(packageName, 0).versionName} - your own TV home") {}

        list.getChildAt(1)?.requestFocus()
    }

    private fun row(title: String, value: String, onClick: () -> Unit) {
        val dp = resources.displayMetrics.density
        val tv = TextView(this).apply {
            text = "$title\n$value"
            textSize = 16f
            setTextColor(getColor(R.color.text))
            setBackgroundResource(R.drawable.tile_bg)
            gravity = Gravity.CENTER_VERTICAL
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (12 * dp).toInt())
            isFocusable = true
            isClickable = true
            setOnClickListener { onClick() }
        }
        list.addView(tv, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (8 * dp).toInt() })
    }

    private fun unhideDialog() {
        val labels = Apps.load(this, icons = false).associate { it.pkg to it.label }
        val pkgs = prefs.hidden.toList()
        val names = pkgs.map { labels[it] ?: it }.toTypedArray()
        val checked = BooleanArray(pkgs.size)
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Show these apps again")
            .setMultiChoiceItems(names, checked) { _, i, on -> checked[i] = on }
            .setPositiveButton("Show") { _, _ ->
                prefs.hidden = pkgs.filterIndexed { i, _ -> !checked[i] }.toSet(); build()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
