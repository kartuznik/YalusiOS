package ru.efim.padoslauncher

import android.view.View
import android.widget.TextView

object Badges {

    fun text(count: Int): String = if (count > 99) "99+" else count.toString()

    /** Hidden at zero; [hidden] covers edit mode, where the «−» badge owns the icon. */
    fun bind(view: TextView?, count: Int, hidden: Boolean = false) {
        view ?: return
        if (count <= 0 || hidden) {
            view.visibility = View.GONE
            return
        }
        view.text = text(count)
        view.visibility = View.VISIBLE
    }
}
