package dev.orbit.remote

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Patterns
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
        label = TextView(this).apply { textSize = 16f; text = "Sending to ${TvStore.current(this@ShareActivity)!!.name}..." }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(label)
            addView(bar)
        })
        setFinishOnTouchOutside(false)

        val uris = streams(intent)
        if (uris.isEmpty()) sendText(intent.getStringExtra(Intent.EXTRA_TEXT) ?: intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: "")
        else sendFiles(uris)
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

    private fun sendText(text: String) {
        // Shared text often has a title before the link ("Watch this! https://youtu.be/..."): use the link.
        val m = Patterns.WEB_URL.matcher(text)
        val link = if (m.find()) m.group() else text.trim()
        if (link.isEmpty()) { finish(); return }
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
                val mime = contentResolver.getType(uri) ?: ""
                val open = uris.size == 1 && (mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/"))
                // The TV needs the size up front; copy to a temporary file when the app sharing doesn't say.
                val tmp: File? = if (knownSize > 0) null else File(cacheDir, "share.tmp").also { f ->
                    contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { i.copyTo(it) } }
                }
                val size = tmp?.length() ?: knownSize
                val input = if (tmp != null) tmp.inputStream() else contentResolver.openInputStream(uri)
                if (input == null) { error = "Can't read $name"; continue }
                error = input.use { TvApi.upload(this, name, size, open, it) { p -> runOnUiThread { bar.progress = p } } } ?: error
                tmp?.delete()
            }
            runOnUiThread {
                Toast.makeText(this, error ?: if (uris.size == 1) "Sent to the TV" else "${uris.size} files sent to the TV",
                    Toast.LENGTH_LONG).show()
                finish()
            }
        }.start()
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
        return name to size
    }
}
