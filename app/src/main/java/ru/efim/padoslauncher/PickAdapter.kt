package ru.efim.padoslauncher

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/** Checklist of apps (icon, name, round check). Tapping a row flips its state through [onToggle]. */
class PickAdapter(
    private val icons: IconCache,
    private val isChecked: (AppInfo) -> Boolean,
    private val onToggle: (AppInfo) -> Unit,
) : RecyclerView.Adapter<PickAdapter.Holder>() {

    private var items: List<AppInfo> = emptyList()

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<AppInfo>) {
        items = list
        notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        var app: AppInfo? = null
    }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_pick, parent, false)
        val h = Holder(view)
        view.setOnClickListener {
            val info = h.app ?: return@setOnClickListener
            onToggle(info)
            bindRow(view, info, isChecked(info), icons)
        }
        return h
    }

    override fun onBindViewHolder(h: Holder, position: Int) {
        h.app = items[position]
        bindRow(h.itemView, items[position], isChecked(items[position]), icons)
    }

    companion object {
        fun bindRow(row: View, info: AppInfo, checked: Boolean, icons: IconCache) {
            icons.load(info, row.findViewById(R.id.pick_icon))
            row.findViewById<TextView>(R.id.pick_label).text = info.label
            val check = row.findViewById<ImageView>(R.id.pick_check)
            if (checked) {
                check.setImageResource(R.drawable.ic_check_mark)
                check.background = Accent.oval()
            } else {
                check.setImageResource(R.drawable.ic_check_off)
                check.background = null
            }
        }
    }
}
