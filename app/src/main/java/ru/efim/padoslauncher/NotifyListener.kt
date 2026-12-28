package ru.efim.padoslauncher

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Notification access for badges, the notification centre, media sessions and «Не беспокоить».
 * Enabled with `cmd notification allow_listener ru.efim.padoslauncher/ru.efim.padoslauncher.NotifyListener`.
 * Callbacks arrive on the main thread.
 */
class NotifyListener : NotificationListenerService() {

    private val hub get() = (application as PadOSApp).notify

    override fun onCreate() {
        super.onCreate()
        LockController.start(this)
    }

    override fun onListenerConnected() {
        val active = try {
            activeNotifications
        } catch (e: SecurityException) {
            null
        }
        hub.attach(this, active ?: emptyArray())
    }

    override fun onListenerDisconnected() = hub.detach(this)

    override fun onNotificationPosted(sbn: StatusBarNotification) = hub.posted(sbn)

    override fun onNotificationRemoved(sbn: StatusBarNotification) = hub.removed(sbn.key)

    override fun onInterruptionFilterChanged(interruptionFilter: Int) = hub.filterChanged()

    override fun onDestroy() {
        hub.detach(this)
        super.onDestroy()
    }
}
