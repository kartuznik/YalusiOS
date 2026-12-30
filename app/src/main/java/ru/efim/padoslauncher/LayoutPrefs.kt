package ru.efim.padoslauncher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One cell of the home grid: an app or a folder of apps. */
sealed class HomeItem {
    data class App(val pkg: String) : HomeItem()
    data class Folder(val id: Long, var title: String, val apps: MutableList<String>) : HomeItem()
}

class LayoutPrefs(context: Context) {

    private val prefs = context.getSharedPreferences("layout", Context.MODE_PRIVATE)

    var dock: List<String>
        get() = read(KEY_DOCK, DEFAULT_DOCK)
        set(value) = write(KEY_DOCK, value)

    /** Home grid in display order. Falls back to the v1.3 favourites list, so upgrades keep the old order. */
    var home: List<HomeItem>
        get() = prefs.getString(KEY_HOME, null)?.let(::parseHome)
            ?: read(KEY_FAV, DEFAULT_FAVORITES).map { HomeItem.App(it) }
        set(value) = prefs.edit().putString(KEY_HOME, encodeHome(value)).apply()

    /** Which view the info card shows: [MODE_CALENDAR], [MODE_NOTE] or [MODE_TASKS]. */
    var cardMode: String
        get() = prefs.getString(KEY_CARD_MODE, MODE_CALENDAR) ?: MODE_CALENDAR
        set(value) = prefs.edit().putString(KEY_CARD_MODE, value).apply()

    var note: String
        get() = prefs.getString(KEY_NOTE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_NOTE, value.take(NOTE_MAX)).apply()

    var showLabels: Boolean
        get() = prefs.getBoolean(KEY_LABELS, true)
        set(value) = prefs.edit().putBoolean(KEY_LABELS, value).apply()

    var glassLevel: Int
        get() = prefs.getInt(KEY_GLASS, GlassDrawable.LEVEL_STANDARD)
        set(value) = prefs.edit().putInt(KEY_GLASS, value).apply()

    /** Index into [Accent.OPTIONS]. */
    var accent: Int
        get() = prefs.getInt(KEY_ACCENT, 0)
        set(value) = prefs.edit().putInt(KEY_ACCENT, value).apply()

    /** [CLOCK_THIN], [CLOCK_ROUND] or [CLOCK_CLASSIC]. */
    var clockStyle: Int
        get() = prefs.getInt(KEY_CLOCK, CLOCK_THIN)
        set(value) = prefs.edit().putInt(KEY_CLOCK, value).apply()

    /** [IconCache.STYLE_OFF] / [IconCache.STYLE_SOFT] / [IconCache.STYLE_TINTED]. */
    var iconStyle: Int
        get() = prefs.getInt(KEY_ICON_STYLE, IconCache.STYLE_OFF)
        set(value) = prefs.edit().putInt(KEY_ICON_STYLE, value).apply()

    var greeting: Boolean
        get() = prefs.getBoolean(KEY_GREETING, true)
        set(value) = prefs.edit().putBoolean(KEY_GREETING, value).apply()

    /** Name after the greeting («Добрый вечер, Люся»); empty means the plain greeting. */
    var greetingName: String
        get() = prefs.getString(KEY_GREETING_NAME, DEFAULT_GREETING_NAME) ?: ""
        set(value) = prefs.edit().putString(KEY_GREETING_NAME, value.trim().take(GREETING_NAME_MAX)).apply()

    var warmTone: Boolean
        get() = prefs.getBoolean(KEY_WARM, true)
        set(value) = prefs.edit().putBoolean(KEY_WARM, value).apply()

    var dockRecents: Boolean
        get() = prefs.getBoolean(KEY_RECENTS, true)
        set(value) = prefs.edit().putBoolean(KEY_RECENTS, value).apply()

    /** Red counters on icons and the notification pill at the top. */
    var notifBadges: Boolean
        get() = prefs.getBoolean(KEY_BADGES, true)
        set(value) = prefs.edit().putBoolean(KEY_BADGES, value).apply()

    /** Left lock button: empty, [LockController.BTN_TORCH], [LockController.BTN_NOTE] or a package. */
    var lockLeft: String
        get() = prefs.getString(KEY_LOCK_LEFT, LockController.BTN_NONE) ?: LockController.BTN_NONE
        set(value) = prefs.edit().putString(KEY_LOCK_LEFT, value).apply()

    var lockRight: String
        get() = prefs.getString(KEY_LOCK_RIGHT, LockController.BTN_NONE) ?: LockController.BTN_NONE
        set(value) = prefs.edit().putString(KEY_LOCK_RIGHT, value).apply()

    /** Night clocks on the charger. Off until chosen, so the usual lock and sleep stay as they are. */
    var standbyCharge: Boolean
        get() = prefs.getBoolean(KEY_STANDBY, false)
        set(value) = prefs.edit().putBoolean(KEY_STANDBY, value).apply()

    /** Night clock face. Until chosen, the home clock style is used. */
    var standbyStyle: Int
        get() = if (prefs.contains(KEY_STANDBY_STYLE)) prefs.getInt(KEY_STANDBY_STYLE, clockStyle) else clockStyle
        set(value) = prefs.edit().putInt(KEY_STANDBY_STYLE, value.coerceIn(CLOCK_THIN, CLOCK_CLASSIC)).apply()

    /** Index into [StandByLook.COLORS]. */
    var standbyColor: Int
        get() = prefs.getInt(KEY_STANDBY_COLOR, StandByLook.WHITE).coerceIn(0, StandByLook.COLORS.lastIndex)
        set(value) = prefs.edit().putInt(KEY_STANDBY_COLOR, value.coerceIn(0, StandByLook.COLORS.lastIndex)).apply()

    /** Double tap on empty home space turns the screen off. Off by default. */
    var doubleTapLock: Boolean
        get() = prefs.getBoolean(KEY_DOUBLE_TAP, false)
        set(value) = prefs.edit().putBoolean(KEY_DOUBLE_TAP, value).apply()

    /** [WallPreset.SYSTEM] or a preset id. */
    var wallpaper: String
        get() = prefs.getString(KEY_WALLPAPER, WallPreset.SYSTEM) ?: WallPreset.SYSTEM
        set(value) = prefs.edit().putString(KEY_WALLPAPER, value).apply()

    /** PadOS's own launch journal, newest first; the dock falls back to it without usage access. */
    var launches: List<String>
        get() = read(KEY_LAUNCHES, emptyList())
        set(value) = write(KEY_LAUNCHES, value.take(LAUNCHES_MAX))

    /** Packages hidden from «Все приложения» (still found by search). */
    var hidden: Set<String>
        get() = if (prefs.contains(KEY_HIDDEN)) read(KEY_HIDDEN, emptyList()).toSet() else DEFAULT_HIDDEN
        set(value) = write(KEY_HIDDEN, value.sorted())

    /** Home grid and dock back to the shipped defaults; labels, glass and hidden apps stay as chosen. */
    fun resetLayout() = prefs.edit().remove(KEY_HOME).remove(KEY_FAV).remove(KEY_DOCK).apply()

    private fun read(key: String, def: List<String>): List<String> =
        prefs.getString(key, null)?.split(',')?.filter { it.isNotBlank() } ?: def

    private fun write(key: String, value: List<String>) =
        prefs.edit().putString(key, value.distinct().joinToString(",")).apply()

    private fun parseHome(json: String): List<HomeItem>? = parseHomeRecords(json)

    private fun encodeHome(items: List<HomeItem>): String = JSONArray().apply {
        items.forEach { item ->
            put(
                when (item) {
                    is HomeItem.App -> JSONObject().put("t", "a").put("p", item.pkg)
                    is HomeItem.Folder -> JSONObject().put("t", "f").put("id", item.id).put("n", item.title)
                        .put("a", JSONArray(item.apps))
                }
            )
        }
    }.toString()

    companion object {
        const val DOCK_MAX = 6
        const val HOME_MAX = 18
        const val NOTE_MAX = 300
        const val MODE_CALENDAR = "calendar"
        const val MODE_NOTE = "note"
        const val MODE_TASKS = "tasks"
        private const val KEY_DOCK = "dock"
        private const val KEY_FAV = "favorites"
        private const val KEY_HOME = "home_v2"
        private const val KEY_CARD_MODE = "card_mode"
        private const val KEY_NOTE = "note"
        private const val KEY_LABELS = "labels"
        private const val KEY_GLASS = "glass_level"
        private const val KEY_HIDDEN = "hidden"
        private const val KEY_ACCENT = "accent"
        private const val KEY_CLOCK = "clock_style"
        private const val KEY_ICON_STYLE = "icon_style"
        private const val KEY_GREETING = "greeting"
        private const val KEY_WARM = "warm_tone"
        private const val KEY_RECENTS = "dock_recents"
        private const val KEY_BADGES = "notif_badges"
        private const val KEY_WALLPAPER = "wallpaper"
        private const val KEY_LOCK_LEFT = "lock_left"
        private const val KEY_LOCK_RIGHT = "lock_right"
        private const val KEY_STANDBY = "standby_charge"
        private const val KEY_STANDBY_STYLE = "standby_style"
        private const val KEY_STANDBY_COLOR = "standby_color"
        private const val KEY_DOUBLE_TAP = "double_tap_lock"
        private const val KEY_LAUNCHES = "launches"
        private const val KEY_GREETING_NAME = "greeting_name"
        const val LAUNCHES_MAX = 8
        const val GREETING_NAME_MAX = 20
        const val DEFAULT_GREETING_NAME = "Люся"

        const val CLOCK_THIN = 0
        const val CLOCK_ROUND = 1
        const val CLOCK_CLASSIC = 2

        val DEFAULT_HIDDEN = setOf("com.android.stk", "com.android.fmradio", "com.android.email")

        val DEFAULT_DOCK = listOf(
            "com.yandex.browser",
            "com.google.android.youtube",
            "ru.plus.bookmate",
            "ru.kinopoisk",
            "com.android.vending",
        )

        val DEFAULT_FAVORITES = listOf(
            "com.vk.vkvideo",
            "ru.ivi.client",
            "ru.rt.video.app.mobile",
            "ru.mts.mtstv",
            "tv.twitch.android.app",
            "ru.litres.android",
            "com.reader.books",
            "com.pinterest",
            "com.google.android.apps.docs.editors.docs",
            "com.happproxy",
            "com.instagram.android",
            "ru.yandex.disk",
        )
    }
}

/** Разбор сетки. Пустой массив — пустой список. Битая запись пропускается. Если не прочиталась ни одна запись или сломан весь JSON, возвращается null. */
internal fun parseHomeRecords(json: String): List<HomeItem>? = try {
    val arr = JSONArray(json)
    val out = ArrayList<HomeItem>(arr.length())
    for (i in 0 until arr.length()) {
        try {
            val o = arr.getJSONObject(i)
            if (o.getString("t") == "f") {
                val apps = o.getJSONArray("a")
                out.add(HomeItem.Folder(o.getLong("id"), o.getString("n"), MutableList(apps.length()) { apps.getString(it) }))
            } else {
                out.add(HomeItem.App(o.getString("p")))
            }
        } catch (_: Exception) {
        }
    }
    if (arr.length() > 0 && out.isEmpty()) null else out
} catch (_: Exception) {
    null
}
