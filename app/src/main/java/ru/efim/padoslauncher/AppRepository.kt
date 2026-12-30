package ru.efim.padoslauncher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import java.text.Collator
import java.util.Locale

data class AppInfo(
    val pkg: String,
    val component: ComponentName,
    val label: String,
    /** [android.content.pm.ApplicationInfo.category]; −1 when the package does not declare one. */
    val category: Int = -1,
)

class AppRepository(private val context: Context) {

    fun load(): List<AppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val collator = Collator.getInstance(Locale("ru"))
        return pm.queryIntentActivities(intent, 0)
            .asSequence()
            .filter { it.activityInfo.packageName != context.packageName }
            .map {
                val ai = it.activityInfo
                AppInfo(
                    ai.packageName,
                    ComponentName(ai.packageName, ai.name),
                    it.loadLabel(pm).toString().trim(),
                    ai.applicationInfo.category,
                )
            }
            .sortedWith(compareBy(collator) { it.label })
            .toList()
    }
}
