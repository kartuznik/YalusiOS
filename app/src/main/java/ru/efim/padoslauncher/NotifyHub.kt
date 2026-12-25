package ru.efim.padoslauncher

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * What [NotifyListener] sees, reduced to badge counts and the rows of the notification centre.
 * Only strings and the content intent are kept: a StatusBarNotification may carry large bitmaps
 * (big pictures, avatars), so it is never stored. Observers are told on the main thread, debounced.
 */
class NotifyHub(private val context: Context) {

    class Item(
        val key: String,
        val pkg: String,
        val title: String?,
        val text: String?,
        val time: Long,
        val intent: PendingIntent?,
        val clearable: Boolean,
        val autoCancel: Boolean,
    )

    private val main = Handler(Looper.getMainLooper())
    private val byKey = LinkedHashMap<String, Item>()
    private val observers = LinkedHashSet<() -> Unit>()
    private var service: NotifyListener? = null

    /** Newest first. */
    var items: List<Item> = emptyList()
        private set
    var counts: Map<String, Int> = emptyMap()
        private set
    val total: Int get() = items.size
    val connected: Boolean get() = service != null

    /** Set by the Control Center while it is open: the «Не беспокоить» tile follows the system state. */
    var onFilterChanged: (() -> Unit)? = null

    val component = ComponentName(context, NotifyListener::class.java)

    fun hasAccess(): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, ENABLED_LISTENERS) ?: return false
        return flat.split(':').any { ComponentName.unflattenFromString(it) == component }
    }

    fun observe(o: () -> Unit) {
        observers += o
    }

    fun unobserve(o: () -> Unit) {
        observers -= o
    }

    fun cancel(keys: Collection<String>) {
        if (keys.isNotEmpty()) service?.cancelNotifications(keys.toTypedArray())
    }

    fun cancelAll() {
        service?.cancelAllNotifications()
    }

    /** [NotificationListenerService.INTERRUPTION_FILTER_UNKNOWN] while not connected. */
    val interruptionFilter: Int
        get() = service?.currentInterruptionFilter ?: NotificationListenerService.INTERRUPTION_FILTER_UNKNOWN

    /** Returns false when there is no connected listener to ask. */
    fun requestInterruptionFilter(filter: Int): Boolean {
        val s = service ?: return false
        s.requestInterruptionFilter(filter)
        return true
    }

    internal fun attach(s: NotifyListener, active: Array<StatusBarNotification>) {
        service = s
        byKey.clear()
        active.sortedBy { it.postTime }.forEach(::put)
        publish()
    }

    internal fun detach(s: NotifyListener) {
        if (service !== s) return
        service = null
        byKey.clear()
        publish()
    }

    internal fun posted(sbn: StatusBarNotification) {
        byKey.remove(sbn.key)
        put(sbn)
        publish()
    }

    internal fun removed(key: String) {
        if (byKey.remove(key) != null) publish()
    }

    internal fun filterChanged() {
        onFilterChanged?.invoke()
    }

    private fun put(sbn: StatusBarNotification) {
        if (!wanted(sbn)) return
        val n = sbn.notification
        val e = n.extras
        val secret = n.visibility == Notification.VISIBILITY_SECRET
        val text = e.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: e.getCharSequence(Notification.EXTRA_TEXT)
            ?: e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.takeLast(2)?.joinToString("\n")
        byKey[sbn.key] = Item(
            key = sbn.key,
            pkg = sbn.packageName,
            title = if (secret) null else e.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.take(TEXT_MAX),
            text = if (secret) null else text?.toString()?.take(TEXT_MAX),
            time = sbn.postTime,
            intent = n.contentIntent,
            clearable = sbn.isClearable,
            autoCancel = n.flags and Notification.FLAG_AUTO_CANCEL != 0,
        )
    }

    /** Like iOS badges: ongoing, foreground-service and group-summary notifications don't count. */
    private fun wanted(sbn: StatusBarNotification): Boolean {
        if (sbn.packageName == context.packageName || sbn.packageName in SYSTEM) return false
        return sbn.notification.flags and SKIP_FLAGS == 0
    }

    private fun publish() {
        val list = byKey.values.sortedByDescending { it.time }
        items = list
        counts = list.groupingBy { it.pkg }.eachCount()
        main.removeCallbacks(dispatch)
        main.postDelayed(dispatch, DISPATCH_DELAY_MS)
    }

    private val dispatch = Runnable { observers.toList().forEach { it() } }

    private companion object {
        const val ENABLED_LISTENERS = "enabled_notification_listeners"
        const val DISPATCH_DELAY_MS = 250L
        const val TEXT_MAX = 300
        const val SKIP_FLAGS = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE or
            Notification.FLAG_GROUP_SUMMARY
        val SYSTEM = setOf("android", "com.android.systemui")
    }
}
