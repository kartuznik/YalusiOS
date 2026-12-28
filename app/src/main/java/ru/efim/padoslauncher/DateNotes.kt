package ru.efim.padoslauncher

import android.content.Context
import java.util.Locale

/**
 * Notes pinned to calendar dates. One string per day, stored under the key `YYYY-MM-DD`
 * in the `date_notes` preferences, so the whole set can be exported to JSON later.
 */
class DateNotes(context: Context) {

    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun get(key: String): String = prefs.getString(key, null).orEmpty()

    fun has(key: String): Boolean = get(key).isNotEmpty()

    /** Blank text removes the note for that day. */
    fun set(key: String, text: String) {
        val value = text.trim().take(MAX)
        if (value.isEmpty()) prefs.edit().remove(key).apply() else prefs.edit().putString(key, value).apply()
    }

    companion object {
        const val MAX = 2000
        private const val FILE = "date_notes"

        /** Month is 1-based here, as in the calendar's human form. */
        fun key(year: Int, month: Int, day: Int): String = String.format(Locale.ROOT, "%04d-%02d-%02d", year, month, day)
    }
}
