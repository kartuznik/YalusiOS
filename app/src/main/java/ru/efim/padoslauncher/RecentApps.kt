package ru.efim.padoslauncher

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Process

/**
 * Last opened apps for the dock. Uses the system usage journal when PadOS has usage access
 * (`appops GET_USAGE_STATS allow`), so apps started from notifications or other apps count too;
 * otherwise PadOS's own launch journal. Launchers, PadOS and the system UI never show up.
 */
class RecentApps(private val context: Context, private val prefs: LayoutPrefs) {

    private val excluded: Set<String> by lazy {
        val pm = context.packageManager
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        pm.queryIntentActivities(home, 0).map { it.activityInfo.packageName }.toSet() +
            setOf(context.packageName, "com.android.systemui", "android")
    }

    fun noteLaunch(pkg: String) {
        prefs.launches = (listOf(pkg) + (prefs.launches - pkg)).take(LayoutPrefs.LAUNCHES_MAX)
    }

    /** Off the main thread: the usage journal of the last days may hold a few thousand events. */
    fun query(count: Int, skip: Set<String>, launchable: (String) -> Boolean): List<String> {
        val ordered = (if (hasUsageAccess()) fromUsage() else null)?.takeIf { it.isNotEmpty() } ?: prefs.launches
        return ordered.asSequence()
            .filter { it !in excluded && it !in skip && launchable(it) }
            .distinct()
            .take(count)
            .toList()
    }

    private fun hasUsageAccess(): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
        @Suppress("DEPRECATION")
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** Packages by their last move to the foreground, newest first. */
    private fun fromUsage(): List<String>? = try {
        val usm = context.getSystemService(UsageStatsManager::class.java)
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(now - WINDOW_MS, now)
        val last = HashMap<String, Long>()
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            @Suppress("DEPRECATION")
            if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) last[e.packageName] = e.timeStamp
        }
        last.entries.sortedByDescending { it.value }.map { it.key }
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val WINDOW_MS = 3 * 24 * 60 * 60 * 1000L
    }
}
