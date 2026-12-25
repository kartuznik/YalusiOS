package ru.efim.padoslauncher

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.EditText
import android.widget.TextView
import java.util.Calendar

/**
 * Accent colour from PadOS settings. A change blends live: while [blend] is set, [color] and [link] report
 * the in-between tones and MainActivity.applyAccent() recolours the views that show them.
 * [color] fills (today, active tiles, checks), [link] is the lighter text tone for «Готово»-style links.
 */
object Accent {

    class Option(val name: Int, val color: Int, val link: Int)

    val OPTIONS = listOf(
        Option(R.string.accent_blue, 0xFF0A84FF.toInt(), 0xFF4CA6FF.toInt()),
        Option(R.string.accent_lavender, 0xFFA98BFF.toInt(), 0xFFC2ABFF.toInt()),
        Option(R.string.accent_pink, 0xFFFF6B9E.toInt(), 0xFFFF8DB5.toInt()),
        Option(R.string.accent_emerald, 0xFF2FD08A.toInt(), 0xFF5EDCA4.toInt()),
    )

    var index = 0
        set(value) {
            field = value.coerceIn(0, OPTIONS.lastIndex)
        }

    /** (color, link) during the 200 ms change animation, null otherwise. */
    var blend: Pair<Int, Int>? = null

    val color: Int get() = blend?.first ?: OPTIONS[index].color
    val link: Int get() = blend?.second ?: OPTIONS[index].link
    val highlight: Int get() = (link and 0x00FFFFFF) or 0x66000000

    /** iPad switches are green; with a non-default accent they follow it. */
    val switchOn: Int get() = if (index == 0) 0xFF34C759.toInt() else color

    fun links(vararg views: TextView) = views.forEach { it.setTextColor(link) }

    fun fill(view: View) {
        view.backgroundTintList = ColorStateList.valueOf(color)
    }

    fun oval(color: Int = this.color) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    /**
     * Selection highlight and caret in the accent. API 27 has no public caret setter, so the editor's
     * cached caret drawables are swapped by reflection; without it the caret just stays blue.
     */
    fun input(edit: EditText) {
        edit.highlightColor = highlight
        try {
            val editorField = TextView::class.java.getDeclaredField("mEditor").apply { isAccessible = true }
            val editor = editorField.get(edit) ?: return
            val caretField = editor.javaClass.getDeclaredField("mCursorDrawable").apply { isAccessible = true }
            val caret = GradientDrawable().apply {
                setColor(link)
                setSize((2 * edit.resources.displayMetrics.density).toInt(), 0)
            }
            @Suppress("UNCHECKED_CAST")
            val slots = caretField.get(editor) as Array<android.graphics.drawable.Drawable?>
            for (i in slots.indices) slots[i] = caret
        } catch (_: Throwable) {
        }
    }
}

/** Time-of-day pieces of the home screen: greeting text and the evening/day glass tone. */
object DayTone {
    const val MORNING = 0
    const val DAY = 1
    const val EVENING = 2
    const val NIGHT = 3

    fun period(hour: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) = when (hour) {
        in 5..11 -> MORNING
        in 12..17 -> DAY
        in 18..22 -> EVENING
        else -> NIGHT
    }

    fun greeting(context: Context, period: Int, name: String): String {
        val plain = context.getString(
            when (period) {
                MORNING -> R.string.greeting_morning
                DAY -> R.string.greeting_day
                EVENING -> R.string.greeting_evening
                else -> R.string.greeting_night
            }
        )
        return if (name.isBlank()) plain else context.getString(R.string.greeting_with_name, plain, name.trim())
    }

    /** Glass tone for now: warm from 18:00 to 06:00, fresh during the day, or neutral when the toggle is off. */
    fun tone(enabled: Boolean, hour: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) = when {
        !enabled -> GlassDrawable.TONE_NEUTRAL
        hour >= 18 || hour < 6 -> GlassDrawable.TONE_WARM
        else -> GlassDrawable.TONE_FRESH
    }
}
