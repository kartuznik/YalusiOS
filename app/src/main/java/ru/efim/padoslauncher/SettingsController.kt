package ru.efim.padoslauncher

import android.app.Activity
import android.content.Intent
import android.view.View
import android.widget.TextView

/**
 * «Настройки PadOS»: the compact root menu. Home toggles live here; «Оформление», «Часы и приветствие»
 * and «Скрытые приложения» open their own sheets (the same ones as the home-screen shortcuts).
 */
class SettingsController(
    activity: Activity,
    root: View,
    private val prefs: LayoutPrefs,
    private val host: SheetHost,
    onClosed: () -> Unit,
) : GlassSheet(activity, root, onClosed) {

    private val labels: IosSwitch = root.findViewById(R.id.settings_labels)
    private val recents: IosSwitch = root.findViewById(R.id.settings_recents)
    private val badges: IosSwitch = root.findViewById(R.id.settings_badges)
    private val badgesSub: TextView = root.findViewById(R.id.settings_badges_sub)
    private val doubleTap: IosSwitch = root.findViewById(R.id.settings_double_tap)
    private val notify = (activity.application as PadOSApp).notify

    init {
        labels.onChange = host::onLabelsChanged
        recents.onChange = host::onRecentsChanged
        doubleTap.onChange = { on -> prefs.doubleTapLock = on }
        badges.onChange = { on ->
            host.onBadgesChanged(on)
            bindBadgesSub()
        }
        root.findViewById<View>(R.id.settings_badges_row).setOnClickListener {
            if (!notify.connected && !notify.hasAccess()) {
                activity.startActivity(
                    Intent(LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        root.findViewById<View>(R.id.settings_edit).setOnClickListener {
            close(animate = false)
            host.onEditHome()
        }
        root.findViewById<View>(R.id.settings_look).setOnClickListener { host.openSheet(APPEARANCE) }
        root.findViewById<View>(R.id.settings_clock).setOnClickListener { host.openSheet(CLOCK) }
        root.findViewById<View>(R.id.settings_hidden).setOnClickListener { host.openSheet(HIDDEN) }
        root.findViewById<View>(R.id.settings_standby).setOnClickListener { host.openSheet(STANDBY) }
        root.findViewById<View>(R.id.settings_lock_left).setOnClickListener { host.openSheet(LOCK_LEFT) }
        root.findViewById<View>(R.id.settings_lock_right).setOnClickListener { host.openSheet(LOCK_RIGHT) }
        root.findViewById<View>(R.id.settings_reset).setOnClickListener { confirmReset() }
        val version = activity.packageManager.getPackageInfo(activity.packageName, 0).versionName
        root.findViewById<TextView>(R.id.settings_version).text = activity.getString(R.string.settings_version, version)
    }

    override fun bind() {
        labels.setChecked(prefs.showLabels, animate = false)
        recents.setChecked(prefs.dockRecents, animate = false)
        badges.setChecked(prefs.notifBadges, animate = false)
        doubleTap.setChecked(prefs.doubleTapLock, animate = false)
        bindBadgesSub()
        root.findViewById<TextView>(R.id.settings_standby_sub).text = standbyLabel()
        val style = activity.getString(ClockStyle.name(prefs.clockStyle))
        val name = prefs.greetingName
        root.findViewById<TextView>(R.id.settings_clock_sub).text =
            if (prefs.greeting && name.isNotBlank()) activity.getString(R.string.settings_clock_sub, style, name) else style
        root.findViewById<TextView>(R.id.settings_hidden_count).text = prefs.hidden.size.toString()
        root.findViewById<TextView>(R.id.settings_lock_left_sub).text = lockLabel(prefs.lockLeft)
        root.findViewById<TextView>(R.id.settings_lock_right_sub).text = lockLabel(prefs.lockRight)
    }

    private fun standbyLabel(): String {
        if (!prefs.standbyCharge) return activity.getString(R.string.standby_off)
        val color = activity.getString(StandByLook.SHORT[prefs.standbyColor])
        val style = activity.getString(ClockStyle.name(prefs.standbyStyle))
        return activity.getString(R.string.standby_state, color, style)
    }

    private fun lockLabel(choice: String): String = when (choice) {
        LockController.BTN_TORCH -> activity.getString(R.string.lock_torch)
        LockController.BTN_NOTE -> activity.getString(R.string.lock_note)
        LockController.BTN_NONE -> activity.getString(R.string.lock_hide)
        else -> (activity.application as PadOSApp).appList?.firstOrNull { it.pkg == choice }?.label
            ?: choice
    }

    /** The row explains itself; only a missing system access gets a line under it. */
    private fun bindBadgesSub() {
        val access = notify.connected || notify.hasAccess()
        badgesSub.visibility = if (access) View.GONE else View.VISIBLE
        if (!access) badgesSub.setText(R.string.settings_badges_no_access)
    }

    private fun confirmReset() = GlassDialog.confirm(
        activity, R.string.settings_reset_title, R.string.settings_reset_message, R.string.settings_reset_ok,
    ) {
        close(animate = false)
        host.onResetLayout()
    }

    private companion object {
        const val LISTENER_SETTINGS = "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"
        const val APPEARANCE = GlassSheet.APPEARANCE
        const val CLOCK = GlassSheet.CLOCK
        const val HIDDEN = GlassSheet.HIDDEN
        const val LOCK_LEFT = GlassSheet.LOCK_LEFT
        const val LOCK_RIGHT = GlassSheet.LOCK_RIGHT
        const val STANDBY = GlassSheet.STANDBY
    }
}
