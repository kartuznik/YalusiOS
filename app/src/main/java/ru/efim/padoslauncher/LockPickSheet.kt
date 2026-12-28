package ru.efim.padoslauncher

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Picks the left or right lock button: hidden, torch, today's note, or an installed app. */
class LockPickSheet(
    activity: Activity,
    root: View,
    private val prefs: LayoutPrefs,
    private val icons: IconCache,
    private val left: Boolean,
    private val apps: () -> List<AppInfo>,
    onClosed: () -> Unit,
) : GlassSheet(activity, root, onClosed) {

    private val list: LinearLayout = root.findViewById(R.id.lock_pick_list)

    override fun bind() {
        root.findViewById<TextView>(R.id.lock_pick_title).setText(
            if (left) R.string.lock_left else R.string.lock_right,
        )
        list.removeAllViews()
        val current = if (left) prefs.lockLeft else prefs.lockRight
        addChoice(LockController.BTN_NONE, activity.getString(R.string.lock_hide), current, null)
        if (Torch.available(activity)) {
            addChoice(LockController.BTN_TORCH, activity.getString(R.string.lock_torch), current, R.drawable.ic_flashlight)
        }
        addChoice(LockController.BTN_NOTE, activity.getString(R.string.lock_note), current, R.drawable.ic_lock_note)
        apps().forEach { info ->
            addChoice(info.pkg, info.label, current, null, info)
        }
    }

    private fun addChoice(id: String, label: String, current: String, icon: Int?, app: AppInfo? = null) {
        val row = LayoutInflater.from(activity).inflate(R.layout.item_pick, list, false)
        val image = row.findViewById<ImageView>(R.id.pick_icon)
        if (app != null) icons.load(app, image)
        else if (icon != null) image.setImageResource(icon)
        else image.setImageDrawable(null)
        row.findViewById<TextView>(R.id.pick_label).text = label
        val check = row.findViewById<ImageView>(R.id.pick_check)
        if (id == current) {
            check.setImageResource(R.drawable.ic_check_mark)
            check.background = Accent.oval()
        } else {
            check.setImageResource(R.drawable.ic_check_off)
            check.background = null
        }
        row.setOnClickListener {
            if (left) prefs.lockLeft = id else prefs.lockRight = id
            close()
        }
        list.addView(row, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
}
