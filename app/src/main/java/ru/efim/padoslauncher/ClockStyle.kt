package ru.efim.padoslauncher

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.widget.TextView

/** Home clock faces: thin Inter Light, soft rounded Nunito, classic system serif (Noto Serif, no APK cost). */
object ClockStyle {

    fun typeface(context: Context, style: Int): Typeface = when (style) {
        LayoutPrefs.CLOCK_ROUND -> context.resources.getFont(R.font.nunito_semibold)
        LayoutPrefs.CLOCK_CLASSIC -> Typeface.SERIF
        else -> context.resources.getFont(R.font.inter_light)
    }

    /** Rounded and serif digits are wider than Inter Light; they get a little less size for the same width. */
    private fun scale(style: Int) = when (style) {
        LayoutPrefs.CLOCK_ROUND -> 0.9f
        LayoutPrefs.CLOCK_CLASSIC -> 0.86f
        else -> 1f
    }

    fun previewSize(style: Int) = 30f * scale(style)

    fun name(style: Int) = when (style) {
        LayoutPrefs.CLOCK_ROUND -> R.string.clock_round
        LayoutPrefs.CLOCK_CLASSIC -> R.string.clock_classic
        else -> R.string.clock_thin
    }

    fun apply(clock: TextView, style: Int) {
        clock.typeface = typeface(clock.context, style)
        val base = clock.resources.getDimension(R.dimen.clock_text)
        clock.setTextSize(TypedValue.COMPLEX_UNIT_PX, base * scale(style))
    }
}
