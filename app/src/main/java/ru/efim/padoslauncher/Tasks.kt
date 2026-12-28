package ru.efim.padoslauncher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One checklist item of the «Дела» card. */
data class TaskItem(val id: Long, val text: String, val done: Boolean)

/** The «Дела» checklist, kept as one JSON array in the `tasks` preferences. */
class Tasks(context: Context) {

    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(): MutableList<TaskItem> = try {
        val arr = JSONArray(prefs.getString(KEY_ITEMS, "[]") ?: "[]")
        MutableList(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            TaskItem(o.getLong("id"), o.getString("text"), o.getBoolean("done"))
        }
    } catch (e: Exception) {
        mutableListOf()
    }

    fun save(items: List<TaskItem>) {
        val arr = JSONArray()
        items.take(MAX_ITEMS).forEach {
            arr.put(JSONObject().put("id", it.id).put("text", it.text).put("done", it.done))
        }
        prefs.edit().putString(KEY_ITEMS, arr.toString()).apply()
    }

    companion object {
        const val MAX_ITEMS = 50
        const val TEXT_MAX = 120
        private const val FILE = "tasks"
        private const val KEY_ITEMS = "items"
    }
}
