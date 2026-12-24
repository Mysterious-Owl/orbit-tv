package dev.orbit.launcher

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/**
 * Tiles for both the favourites row and the all-apps grid.
 * OK opens the app; long-press OK or the Menu key opens the options menu.
 */
class AppAdapter(
    private val tileWidthPx: Int?,          // fixed width for the horizontal row, null = fill grid cell
    private val onOpen: (AppEntry) -> Unit,
    private val onOptions: (AppEntry, Int) -> Unit,
) : RecyclerView.Adapter<AppAdapter.Holder>() {

    var items: List<AppEntry> = emptyList()
        set(v) {
            field = v
            notifyDataSetChanged()
        }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.icon)
        val label: TextView = view.findViewById(R.id.label)
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
        tileWidthPx?.let { v.layoutParams.width = it }
        v.setOnFocusChangeListener { view, hasFocus ->
            val s = if (hasFocus) 1.08f else 1f
            view.animate().scaleX(s).scaleY(s).setDuration(120).start()
            view.elevation = if (hasFocus) 8f else 0f
        }
        return Holder(v)
    }

    override fun onBindViewHolder(h: Holder, position: Int) {
        val app = items[position]
        h.icon.setImageDrawable(app.icon)
        h.label.text = app.label
        h.itemView.contentDescription = app.label
        h.itemView.setOnClickListener { onOpen(app) }
        h.itemView.setOnLongClickListener {
            onOptions(app, h.bindingAdapterPosition); true
        }
        h.itemView.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_UP) {
                onOptions(app, h.bindingAdapterPosition); true
            } else false
        }
    }
}
