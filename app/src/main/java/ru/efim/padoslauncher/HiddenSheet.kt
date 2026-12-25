package ru.efim.padoslauncher

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout

/** «Скрытые приложения»: hidden apps first, then the rest alphabetically; a tap toggles. */
class HiddenSheet(
    activity: Activity,
    root: View,
    private val prefs: LayoutPrefs,
    private val icons: IconCache,
    private val allApps: () -> List<AppInfo>,
    private val host: SheetHost,
    onClosed: () -> Unit,
) : GlassSheet(activity, root, onClosed) {

    private val list: LinearLayout = root.findViewById(R.id.hidden_list)

    override fun bind() {
        val hidden = prefs.hidden
        val apps = allApps().sortedWith(compareByDescending<AppInfo> { it.pkg in hidden }.thenBy { it.label.lowercase() })
        list.removeAllViews()
        val inflater = LayoutInflater.from(activity)
        apps.forEach { info ->
            val row = inflater.inflate(R.layout.item_pick, list, false)
            PickAdapter.bindRow(row, info, info.pkg in hidden, icons)
            row.setOnClickListener {
                val now = prefs.hidden.toMutableSet()
                if (!now.add(info.pkg)) now.remove(info.pkg)
                prefs.hidden = now
                PickAdapter.bindRow(row, info, info.pkg in now, icons)
                host.onHiddenChanged()
            }
            list.addView(row, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }
}
