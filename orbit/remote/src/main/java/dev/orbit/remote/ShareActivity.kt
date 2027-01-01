package dev.orbit.remote

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Patterns
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * "Send to TV" in the phone's share menu.
 *  - Links (YouTube or any web page) open in Orbit Browser on the TV.
 *  - Other text is searched.
 *  - Photos, videos and other files are sent to the TV (Download/Orbit); a single
 *    photo or video opens on the TV right away.
 * Any app can open this screen, so nothing is sent before the user taps Send.
 */
class ShareActivity : Activity() {

    private lateinit var label: TextView
    private lateinit var bar: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (TvStore.current(this) == null) {
            Toast.makeText(this, "Open Orbit Remote and connect to your TV first", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, ConnectActivity::class.java))
            finish(); return
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val uris = streams(intent).filter { it.scheme == "content" }   // never a path into this app's own files
        val link = if (uris.isEmpty()) link(intent.getStringExtra(Intent.EXTRA_TEXT) ?: intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: "") else ""
        if (uris.isEmpty() && link.isEmpty()) {
            Toast.makeText(this, "Nothing to send", Toast.LENGTH_SHORT).show()
            finish(); return
        }
        label = TextView(this).apply { textSize = 16f; text = "${TvStore.current(this@ShareActivity)!!.name}\n\n${what(uris, link)}" }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE }
        val buttons = LinearLayout(this).apply {
            gravity = Gravity.END
            setPadding(0, pad / 2, 0, 0)
            addView(button("Cancel") { finish() })
            addView(button("Send") {
                visibility = View.GONE
                bar.visibility = View.VISIBLE
                if (uris.isEmpty()) sendLink(link) else sendFiles(uris)
            })
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(TextView(context).apply { textSize = 20f; text = "Send to TV?" })
            addView(label)
            addView(bar)
            addView(buttons)
        })
        setFinishOnTouchOutside(false)
    }

    private fun button(name: String, onClick: () -> Unit) = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
        text = name
        isAllCaps = false
        textSize = 16f
        setTextColor(getColor(R.color.accent))
        filterTouchesWhenObscured = true   // not through a window another app put over this one
        minHeight = (48 * resources.displayMetrics.density).toInt()
        setOnClickListener { onClick() }
    }

    /** What is about to be sent, in words. */
    private fun what(uris: List<Uri>, link: String): String = when {
        uris.size == 1 -> info(uris[0]).first + if (opens(uris)) "\n\nIt opens on the TV." else "\n\nSaved on the TV in Received files."
        uris.isNotEmpty() -> "${uris.size} files\n" + uris.take(3).joinToString("\n") { info(it).first } + (if (uris.size > 3) "\n..." else "") +
            "\n\nSaved on the TV in Received files."
        Patterns.WEB_URL.matcher(link).matches() -> "${link.take(300)}\n\nThis link opens on the TV."
        else -> "\u201C${link.take(300)}\u201D\n\nThe TV searches for this."
    }

    private fun opens(uris: List<Uri>): Boolean {
        val mime = contentResolver.getType(uris.singleOrNull() ?: return false) ?: ""
        return mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/")
    }

    @Suppress("DEPRECATION")
    private fun streams(i: Intent): List<Uri> = when (i.action) {
        Intent.ACTION_SEND_MULTIPLE ->
            if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) ?: emptyList()
            else i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
        else -> listOfNotNull(
            if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else i.getParcelableExtra(Intent.EXTRA_STREAM)
        )
    }

    /** Shared text often has a title before the link ("Watch this! https://youtu.be/..."): use the link. */
    private fun link(text: String): String {
        val m = Patterns.WEB_URL.matcher(text)
        return if (m.find()) m.group() else text.trim()
    }

    private fun sendLink(link: String) {
        label.text = "Opening on the TV..."
        bar.isIndeterminate = true
        Thread {
            val err = TvApi.post(this, "/api/url", link)
            runOnUiThread {
                Toast.makeText(this, err ?: "Opening on the TV", Toast.LENGTH_SHORT).show()
                finish()
            }
        }.start()
    }

    private fun sendFiles(uris: List<Uri>) {
        Thread {
            var error: String? = null
            for ((n, uri) in uris.withIndex()) {
                val (name, knownSize) = info(uri)
                runOnUiThread { label.text = "Sending ${n + 1}/${uris.size}: $name"; bar.progress = 0 }
                error = try { sendFile(uri, name, knownSize, opens(uris)) } catch (_: Exception) { "Can't read $name" } ?: error
            }
            runOnUiThread {
                Toast.makeText(this, error ?: if (uris.size == 1) "Sent to the TV" else "${uris.size} files sent to the TV",
                    Toast.LENGTH_LONG).show()
                finish()
            }
        }.start()
    }

    /** Returns the error text or null. */
    private fun sendFile(uri: Uri, name: String, knownSize: Long, open: Boolean): String? {
        var tmp: File? = null
        try {
            // The TV needs the size up front; copy to a temporary file when the app sharing doesn't say.
            if (knownSize <= 0) tmp = File.createTempFile("share", null, cacheDir).also { f ->
                contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { i.copyTo(it) } }
            }
            val input = tmp?.inputStream() ?: contentResolver.openInputStream(uri) ?: return "Can't read $name"
            return input.use { TvApi.upload(this, name, tmp?.length() ?: knownSize, open, it) { p -> runOnUiThread { bar.progress = p } } }
        } finally { tmp?.delete() }
    }

    private fun info(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        var size = -1L
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        } catch (_: Exception) {}
        return name.take(200) to size
    }
}
