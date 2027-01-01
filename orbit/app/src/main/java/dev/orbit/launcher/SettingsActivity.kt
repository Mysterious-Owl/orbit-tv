package dev.orbit.launcher

import dev.orbit.shared.Updates
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Settings in groups: groups on the left, the rows of the highlighted group on the right.
 * Built in code (no XML needed). Changing a setting only updates the texts of the rows on
 * screen, so the highlight stays on the row that was changed.
 */
class SettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var auth: PhoneAuth
    private var shownPhones = listOf<String>()
    private lateinit var groups: LinearLayout
    private lateinit var rows: LinearLayout
    private lateinit var scroll: ScrollView
    private var shown = -1
    private val refreshers = mutableListOf<() -> Unit>()
    private var dp = 1f

    private val content = listOf<Pair<String, () -> Unit>>(
        "Home screen" to ::homeRows,
        "Phone remote" to ::remoteRows,
        "Hidden apps" to ::hiddenRows,
        "Android settings" to ::androidRows,
        "About" to ::aboutRows,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        auth = Phones.auth(this)
        dp = resources.displayMetrics.density

        // 960dp wide: 48 edge + 240 groups + 44 gap + 580 rows + 48 edge
        val root = LinearLayout(this).apply { setPadding(px(48), px(36), px(48), 0) }
        groups = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        groups.addView(TextView(this).apply {
            text = getString(R.string.settings_short)
            textSize = 30f
            typeface = MEDIUM
            setTextColor(getColor(R.color.text))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(HEADER)))
        content.forEachIndexed { i, (name, _) -> groups.addView(group(name, i), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, px(50)).apply { bottomMargin = px(6) }) }
        root.addView(groups, LinearLayout.LayoutParams(px(240), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = px(44) })

        rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, px(32))
        }
        scroll = ScrollView(this).apply {
            isFocusable = false
            isVerticalScrollBarEnabled = false
            addView(rows)
        }
        root.addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { topMargin = px(HEADER - 4) })
        setContentView(root)
        // Up / Down stay in the list of groups instead of jumping across to the rows.
        val views = (0 until content.size).map { groups.getChildAt(it + 1) }
        views.first().let { it.nextFocusUpId = it.id }
        views.last().let { it.nextFocusDownId = it.id }
        show(0)
        views.first().requestFocus()
    }

    override fun onPause() {
        Updates.onChange = null
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        Updates.onChange = ::refresh
        // After pairing a phone the list has new rows; otherwise only texts can have changed (e.g. Accessibility).
        if (shown == REMOTE && shownPhones != auth.phones().map { it.id }) rebuild() else refresh()
    }

    private fun refresh() = refreshers.forEach { it() }

    /** Draws the rows of this group again and keeps the highlight at the same place. */
    private fun rebuild() {
        val at = rows.focusedChild?.let { rows.indexOfChild(it) } ?: -1
        val index = shown
        if (at >= 0) groups.getChildAt(index + 1).requestFocus()   // never on a row that is about to go
        shown = -1
        show(index)
        if (at >= 0) (minOf(at, rows.childCount - 1) downTo 0).map { rows.getChildAt(it) }.firstOrNull { it.isFocusable }?.requestFocus()
    }

    // ------------------------------------------------------------------ groups

    private fun group(name: String, index: Int) = TextView(this).apply {
        id = View.generateViewId()
        text = name
        textSize = 19f
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(18), 0, px(12), 0)
        setTextColor(getColorStateList(R.color.group_text))
        setBackgroundResource(R.drawable.group_bg)
        isFocusable = true
        isClickable = true
        setOnFocusChangeListener { _, has ->
            typeface = if (has) MEDIUM else Typeface.DEFAULT
            if (has) show(index)
        }
        setOnClickListener { show(index); rows.getChildAt(0)?.requestFocus() }
    }

    private fun show(index: Int) {
        if (index == shown) return
        shown = index
        for (i in content.indices) groups.getChildAt(i + 1).isSelected = i == index
        refreshers.clear()
        rows.removeAllViews()
        content[index].second()
        refresh()
        scroll.scrollTo(0, 0)
        // Left goes back to this group; Up / Down stop at the ends of the rows.
        val group = groups.getChildAt(index + 1)
        val all = (0 until rows.childCount).map { rows.getChildAt(it) }.filter { it.isFocusable }
        all.forEach { it.nextFocusLeftId = group.id }
        all.firstOrNull()?.let { it.nextFocusUpId = it.id }
        all.lastOrNull()?.let { it.nextFocusDownId = it.id }
        group.nextFocusRightId = all.firstOrNull()?.id ?: group.id
    }

    private fun homeRows() {
        switch("24-hour clock", { if (prefs.use24h) "The clock shows 21:30" else "The clock shows 9:30" }, { prefs.use24h }) {
            prefs.use24h = !prefs.use24h
        }
        row("After power-on, show", { if (prefs.bootToOrbit) "Orbit comes up by itself" else "The TV starts as Xiaomi set it" },
            { if (prefs.bootToOrbit) "Orbit home" else "Live TV" }) {
            prefs.bootToOrbit = !prefs.bootToOrbit
        }
    }

    private fun remoteRows() {
        switch("Phone remote", { "Control the TV from a phone on the same Wi-Fi" }, { prefs.remoteEnabled }) {
            prefs.remoteEnabled = !prefs.remoteEnabled
            RemoteService.syncWithPrefs(this)
        }
        switch("Remote in web browsers", { if (prefs.browsersAllowed) "Works on a laptop too, but is not encrypted" else "Only the Orbit Remote app, always encrypted" },
            { prefs.browsersAllowed }) { prefs.browsersAllowed = !prefs.browsersAllowed }
        row("Pairing code", { "Works only while it shows on the screen" }, { "New code" }) {
            startActivity(Intent(this, PairActivity::class.java))
        }
        row("Arrow keys and typing", { if (OrbitAccessibilityService.instance != null) "Allowed" else "Turn it on in Accessibility" },
            { if (OrbitAccessibilityService.instance != null) DONE else "Allow" }) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        row("Full control", {
            when (Agent.state) {
                "waiting" -> "Accept \"Allow USB debugging\" on the TV. Tick Always allow"
                else -> "Screen view, closing apps, clearing memory"
            }
        }, {
            when (Agent.state) { "connected" -> DONE; "waiting" -> "Waiting"; else -> "Connect" }
        }) {
            Agent.connectAsync(this, waitMs = 120_000) { ok -> runOnUiThread {
                refresh()
                if (!ok) Toast.makeText(this, TvSystem.agentError(), Toast.LENGTH_LONG).show()
            } }
            Toast.makeText(this, "Connecting... accept the popup if it appears", Toast.LENGTH_LONG).show()
        }
        row("Open links from the phone in", { if (prefs.linksInBrowser) "YouTube links too" else "Such as the YouTube app" },
            { if (prefs.linksInBrowser) "Orbit Browser" else "Matching app" }) {
            prefs.linksInBrowser = !prefs.linksInBrowser
        }
        val phones = auth.phones()
        shownPhones = phones.map { it.id }
        if (phones.isEmpty()) return
        heading("Paired phones")
        for (p in phones.sortedByDescending { it.pairedAt }) {
            val day = java.text.DateFormat.getDateInstance().format(java.util.Date(p.pairedAt))
            row(p.name, { "Paired $day" }, { "Remove" }) { confirmRemove(p) }
        }
        row("All paired phones", { if (phones.size == 1) "1 phone" else "${phones.size} phones" }, { "Remove all" }) { confirmRemove(null) }
    }

    /** One switch per hidden app. An app turned on again stays in the list until you leave, so a slip is easy to undo. */
    private fun hiddenRows() {
        val apps = prefs.hidden.mapNotNull { pkg -> Apps.label(this, pkg)?.let { it to pkg } }.sortedBy { it.first.lowercase() }
        if (apps.isEmpty()) {
            note("No hidden apps. To hide one, hold OK on it on the home screen.")
            return
        }
        for ((label, pkg) in apps) {
            switch(label, { if (pkg in prefs.hidden) "Hidden" else "Shown on the home screen" }, { pkg !in prefs.hidden }) {
                prefs.hidden = if (pkg in prefs.hidden) prefs.hidden - pkg else prefs.hidden + pkg
            }
        }
    }

    private fun androidRows() {
        row("Android settings", { "Wi-Fi, picture, sound, apps" }, { "Open" }) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun aboutRows() {
        row("App update", { Updates.status(this) }, { if (Updates.available(this) != null) "Install" else "Check" }) { Updates.tap(this) }
        note("Orbit ${Updates.current(this)}\nYour own TV home, with no ads.")
        Updates.checkDaily(this)
    }

    /** Unpairs one phone, or all of them (null). */
    private fun confirmRemove(p: PhoneAuth.Phone?) {
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(if (p == null) "Remove all paired phones?" else "Remove ${p.name}?")
            .setMessage(if (p == null) "Every phone and laptop will have to pair again." else "It can't control the TV any more until it pairs again.")
            .setPositiveButton(if (p == null) "Remove all" else "Remove") { _, _ ->
                if (p == null) auth.removeAll() else auth.remove(p.id)
                Cast.end()   // in case that phone is sharing its screen
                rebuild()
            }
            .setNegativeButton("Cancel", null)
            .show()
            .getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
    }

    // ------------------------------------------------------------------ rows

    private fun switch(title: String, detail: () -> String, on: () -> Boolean, onClick: () -> Unit) {
        val sw = ImageView(this).apply { setImageResource(R.drawable.switch_bg) }
        addRow(title, detail, sw, {
            sw.isSelected = on()
            sw.contentDescription = if (on()) "On" else "Off"
        }, onClick)
    }

    private fun row(title: String, detail: () -> String, value: () -> String, onClick: () -> Unit) {
        val tv = label(18f, R.color.accent).apply { typeface = MEDIUM }
        addRow(title, detail, tv, {
            // A finished step shows as a green tick.
            val done = value() == DONE
            tv.text = if (done) "" else value()
            tv.contentDescription = if (done) "Done" else null
            tv.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, if (done) R.drawable.ic_line_check else 0, 0)
        }, onClick)
    }

    private fun addRow(title: String, detail: () -> String, end: View, refreshEnd: () -> Unit, onClick: () -> Unit) {
        val sub = label(15f, R.color.text_dim)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(18f, R.color.text).apply { text = title })
            addView(sub)
        }
        val r = LinearLayout(this).apply {
            id = View.generateViewId()
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(73)
            setPadding(px(20), px(10), px(20), px(10))
            setBackgroundResource(R.drawable.tile_bg)
            isFocusable = true
            isClickable = true
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(end, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = px(16) })
            setOnClickListener { onClick(); refresh() }
        }
        refreshers += { sub.text = detail(); refreshEnd() }
        rows.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = px(10) })
    }

    private fun heading(s: String) = rows.addView(label(16f, R.color.text_dim).apply {
        text = s
        setPadding(px(20), px(12), px(20), px(10))
    })

    private fun note(s: String) = rows.addView(label(19f, R.color.text_dim).apply {
        text = s
        setPadding(px(20), px(12), px(20), px(12))
        setLineSpacing(4 * dp, 1f)
    })

    private fun label(size: Float, color: Int) = TextView(this).apply {
        textSize = size
        setTextColor(getColor(color))
    }

    private fun px(v: Int) = (v * dp).toInt()

    companion object {
        private const val DONE = "done"
        private const val REMOTE = 1   // "Phone remote" in [content]
        private const val HEADER = 62
        private val MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}
