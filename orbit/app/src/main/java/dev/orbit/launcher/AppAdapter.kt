package dev.orbit.launcher

import android.content.res.ColorStateList
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/** One big tile on the home screen: a favourite app, or a connected input / USB drive. */
data class BigTile(val app: AppEntry?, val source: Source?) {
    val label get() = app?.label ?: source!!.label
}

/** Shared by both tile lists: focus zoom, and swapping items without disturbing tiles that stay the same. */
abstract class TileAdapter<T>(private val layout: Int) : RecyclerView.Adapter<TileAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.icon)
        val label: TextView = view.findViewById(R.id.label)
    }

    /** Tiles before the first difference are left alone, so the highlight stays on them. */
    var items: List<T> = emptyList()
        set(v) {
            val old = field
            val same = old.zip(v).takeWhile { (a, b) -> a == b }.size
            field = v
            if (old.size > same) notifyItemRangeRemoved(same, old.size - same)
            if (v.size > same) notifyItemRangeInserted(same, v.size - same)
        }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val v = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        v.setOnFocusChangeListener { view, hasFocus ->
            val s = if (hasFocus) 1.04f else 1f
            view.animate().scaleX(s).scaleY(s).setDuration(120).start()
        }
        return Holder(v)
    }

    /** OK opens the tile; hold OK or press Menu for the options. */
    protected fun actions(h: Holder, onOpen: () -> Unit, onOptions: (() -> Unit)?) {
        h.itemView.setOnClickListener { onOpen() }
        if (onOptions == null) {
            h.itemView.setOnLongClickListener(null)
            h.itemView.isLongClickable = false
            h.itemView.setOnKeyListener(null)
            return
        }
        h.itemView.setOnLongClickListener { onOptions(); true }
        h.itemView.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_UP) {
                onOptions(); true
            } else false
        }
    }
}

/** The "All apps" grid. */
class AppAdapter(
    private val onOpen: (AppEntry) -> Unit,
    private val onOptions: (AppEntry) -> Unit,
) : TileAdapter<AppEntry>(R.layout.item_app) {

    override fun onBindViewHolder(h: Holder, position: Int) {
        val app = items[position]
        h.icon.setImageDrawable(app.icon)
        h.label.text = app.label
        h.itemView.contentDescription = app.label
        actions(h, { onOpen(app) }, { onOptions(app) })
    }
}

/** The big, flat-coloured row: favourites first, connected inputs at the end. */
class BigTileAdapter(
    private val onOpenApp: (AppEntry) -> Unit,
    private val onOptions: (AppEntry) -> Unit,
    private val onOpenSource: (Source) -> Unit,
) : TileAdapter<BigTile>(R.layout.item_big) {

    override fun onBindViewHolder(h: Holder, position: Int) {
        val t = items[position]
        h.label.text = t.label
        h.itemView.contentDescription = if (t.source != null) "${t.label}, connected" else t.label
        val (color, glyph) = look(t)
        h.itemView.backgroundTintList = ColorStateList.valueOf(color)
        if (glyph != null) h.icon.setImageResource(glyph) else h.icon.setImageDrawable(t.app?.icon)
        if (t.app != null) actions(h, { onOpenApp(t.app) }, { onOptions(t.app) })
        else actions(h, { onOpenSource(t.source!!) }, null)
    }

    /** Tile colour, and a line icon for the tiles Orbit knows (other apps show their own icon). */
    private fun look(t: BigTile): Pair<Int, Int?> = when (t.app?.pkg) {
        Apps.YT_ID -> 0xFFB3262A.toInt() to R.drawable.ic_line_play
        Apps.YT_APP -> 0xFF7A2B3A.toInt() to R.drawable.ic_line_play
        BrowserLink.APP_ID -> 0xFF28559B.toInt() to R.drawable.ic_line_globe
        Apps.FILES_ID -> 0xFF24694A.toInt() to R.drawable.ic_line_folder
        Sources.LIVE_TV -> 0xFF8A4A22.toInt() to R.drawable.ic_line_tv
        null -> 0xFF3A4460.toInt() to if (t.source?.kind == "usb") R.drawable.ic_line_usb else R.drawable.ic_line_plug
        else -> 0xFF2F3A52.toInt() to null
    }
}
