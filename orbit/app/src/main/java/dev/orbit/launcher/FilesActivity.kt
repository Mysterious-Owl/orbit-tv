package dev.orbit.launcher

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.util.LruCache
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors

/**
 * Orbit Files: one place for everything stored on the TV, replacing the two
 * Gallery apps. Received files, Photos, Videos, Music, TV storage and USB drives.
 * OK opens, Menu / long-press OK offers Delete.
 */
class FilesActivity : Activity() {

    private data class Section(val label: String, val load: () -> List<FileItem>, val root: File? = null)

    private lateinit var sidebar: LinearLayout
    private lateinit var title: TextView
    private lateinit var empty: TextView
    private lateinit var grid: RecyclerView
    private val adapter = Adapter()
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(2)
    private val thumbs = object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private var sections: List<Section> = emptyList()
    private var current: Section? = null
    /** Folder being shown inside a storage section (null = section's own list). */
    private var folder: File? = null
    private var dp = 1f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dp = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((24 * dp).toInt(), (20 * dp).toInt(), (24 * dp).toInt(), (12 * dp).toInt())
        }
        sidebar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sideScroll = android.widget.ScrollView(this).apply { addView(sidebar); isVerticalScrollBarEnabled = false }
        root.addView(sideScroll, LinearLayout.LayoutParams((190 * dp).toInt(), ViewGroup.LayoutParams.MATCH_PARENT))

        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        title = TextView(this).apply {
            textSize = 20f
            setTextColor(getColor(R.color.text))
            setPadding((10 * dp).toInt(), 0, 0, (8 * dp).toInt())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.START
        }
        empty = TextView(this).apply {
            textSize = 15f
            setTextColor(getColor(R.color.text_dim))
            setPadding((10 * dp).toInt(), (20 * dp).toInt(), 0, 0)
            visibility = View.GONE
        }
        grid = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@FilesActivity, 5)
            adapter = this@FilesActivity.adapter
            itemAnimator = null
        }
        right.addView(title)
        right.addView(empty)
        right.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = (14 * dp).toInt()
        })
        setContentView(root)
        buildSections()
        show(sections[0])
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    private fun buildSections() {
        val list = mutableListOf(
            Section("\u2B07  Received", { Files.list(Files.receivedDir()).sortedByDescending { it.file.lastModified() } }, Files.receivedDir()),
            Section("\uD83D\uDDBC  Photos", { Files.media(this, "image") }),
            Section("\uD83C\uDFAC  Videos", { Files.media(this, "video") }),
            Section("\uD83C\uDFB5  Music", { Files.media(this, "audio") }),
            Section("\uD83D\uDCC1  TV storage", { Files.list(Files.internal) }, Files.internal),
        )
        for (u in Files.usbRoots()) list += Section("\uD83D\uDCBE  USB ${u.name}", { Files.list(u) }, u)
        sections = list
        sidebar.removeAllViews()
        for (s in sections) {
            sidebar.addView(TextView(this).apply {
                text = s.label
                textSize = 15f
                setTextColor(getColor(R.color.text))
                setBackgroundResource(R.drawable.tile_bg)
                setPadding((14 * dp).toInt(), (11 * dp).toInt(), (10 * dp).toInt(), (11 * dp).toInt())
                isFocusable = true
                isClickable = true
                setOnClickListener { show(s, grab = true) }
                setOnFocusChangeListener { _, f -> if (f && current != s) show(s) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (6 * dp).toInt()
            })
        }
    }

    /** [grab]: highlight a file once the list is there: [on], or else the first one. */
    private fun show(s: Section, dir: File? = null, grab: Boolean = false, on: File? = null) {
        current = s
        folder = dir
        title.text = when {
            dir != null -> dir.path.removePrefix(Files.internal.path).ifEmpty { "/" }
            else -> s.label.substringAfter("  ")
        }
        val token = Any()
        loadToken = token
        io.execute {
            val items = if (dir != null) Files.list(dir) else s.load()
            main.post {
                if (loadToken !== token) return@post
                // The highlighted tile goes away with the old list. Without this the highlight would
                // land on the first section in the sidebar, which would open that section.
                if (grab) sidebar.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                adapter.items = items
                if (grab) focusItem(s, items.indexOfFirst { it.file == on }.coerceAtLeast(0))
                empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                empty.text = if (s.label.contains("Received") && dir == null)
                    "Nothing yet. Send files from your phone: Orbit remote > Send." else "Empty"
            }
        }
    }

    private var loadToken: Any? = null

    private fun focusItem(s: Section, index: Int) {
        grid.scrollToPosition(index)
        grid.postOnAnimation { grid.post {   // after the new tiles are laid out
            sidebar.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
            val tile = grid.findViewHolderForAdapterPosition(index)?.itemView
            (tile ?: sidebar.getChildAt(sections.indexOf(s).coerceAtLeast(0)))?.requestFocus()
        } }
    }

    @Deprecated("Back walks up folders first")
    override fun onBackPressed() {
        val s = current
        val f = folder
        if (s != null && f != null) {
            val parent = f.parentFile
            if (s.root != null && parent != null && f != s.root && f.path.startsWith(s.root.path)) {
                if (parent.path == s.root.path) show(s, grab = true, on = f) else show(s, parent, grab = true, on = f)
            } else show(s, grab = true)
            return
        }
        if (grid.hasFocus()) { sidebar.getChildAt(sections.indexOf(s).coerceAtLeast(0))?.requestFocus(); return }
        super.onBackPressed()
    }

    private fun open(item: FileItem) {
        if (item.isDir) {
            show(current!!, item.file, grab = true)
            return
        }
        if (!Files.open(this, item.file, adapter.items.map { it.file })) {
            Toast.makeText(this, "No app on the TV can open .${item.file.extension} files", Toast.LENGTH_LONG).show()
        }
    }

    private fun options(item: FileItem) {
        val f = item.file
        val info = "${if (item.isDir) "Folder" else Files.sizeText(f.length())}  \u00B7  " +
            DateFormat.format("d MMM yyyy, HH:mm", f.lastModified())
        val actions = mutableListOf<Pair<String, () -> Unit>>("Open" to { open(item) })
        if (f.canWrite()) actions += "Delete" to { confirmDelete(item) }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(f.name + "\n" + info)
            .setItems(actions.map { it.first }.toTypedArray()) { _, i -> actions[i].second() }
            .show()
    }

    private fun confirmDelete(item: FileItem) {
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Delete ${item.file.name}?")
            .setMessage(if (item.isDir) "The folder and everything in it will be deleted." else "This can't be undone.")
            .setPositiveButton("Delete") { _, _ ->
                val ok = if (item.isDir) item.file.deleteRecursively() else item.file.delete()
                Toast.makeText(this, if (ok) "Deleted" else "Can't delete (USB drives are read-only for apps)", Toast.LENGTH_SHORT).show()
                val i = adapter.items.indexOf(item)
                val next = if (ok) adapter.items.getOrNull(i + 1) ?: adapter.items.getOrNull(i - 1) else item
                current?.let { show(it, folder, grab = true, on = next?.file) }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.H>() {
        var items: List<FileItem> = emptyList()
            set(v) { field = v; notifyDataSetChanged() }

        inner class H(v: View) : RecyclerView.ViewHolder(v) {
            val symbol: TextView = v.findViewById(R.id.symbol)
            val thumb: ImageView = v.findViewById(R.id.thumb)
            val name: TextView = v.findViewById(R.id.name)
            val info: TextView = v.findViewById(R.id.info)
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): H {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_file, parent, false)
            v.setOnFocusChangeListener { view, f ->
                val s = if (f) 1.06f else 1f
                view.animate().scaleX(s).scaleY(s).setDuration(110).start()
            }
            return H(v)
        }

        override fun onBindViewHolder(h: H, position: Int) {
            val item = items[position]
            val f = item.file
            h.name.text = item.label
            h.info.text = if (item.isDir) "Folder" else
                Files.sizeText(f.length()) + "  \u00B7  " + DateFormat.format("d MMM", f.lastModified())
            h.symbol.text = when (item.kind) {
                "folder" -> "\uD83D\uDCC1"; "image" -> "\uD83D\uDDBC"; "video" -> "\uD83C\uDFAC"
                "audio" -> "\uD83C\uDFB5"; "apk" -> "\uD83D\uDCE6"; "doc" -> "\uD83D\uDCC4"; else -> "\uD83D\uDCC3"
            }
            h.symbol.gravity = Gravity.CENTER
            h.thumb.visibility = View.GONE
            h.thumb.tag = f.path
            if (item.kind == "image" || item.kind == "video") {
                val cached = thumbs.get(f.path)
                if (cached != null) {
                    h.thumb.setImageBitmap(cached); h.thumb.visibility = View.VISIBLE
                } else {
                    io.execute {
                        val b = Files.thumbnail(f, (150 * dp).toInt()) ?: return@execute
                        thumbs.put(f.path, b)
                        main.post {
                            if (h.thumb.tag == f.path) { h.thumb.setImageBitmap(b); h.thumb.visibility = View.VISIBLE }
                        }
                    }
                }
            }
            h.itemView.setOnClickListener { open(item) }
            h.itemView.setOnLongClickListener { options(item); true }
            h.itemView.setOnKeyListener { _, code, e ->
                if (code == KeyEvent.KEYCODE_MENU && e.action == KeyEvent.ACTION_UP) { options(item); true } else false
            }
        }
    }
}
