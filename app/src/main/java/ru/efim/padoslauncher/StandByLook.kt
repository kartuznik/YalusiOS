package ru.efim.padoslauncher

/** Night clock colours. [ACCENT] follows the current PadOS accent. */
object StandByLook {
    const val WHITE = 0
    const val AMBER = 1
    const val RED = 2
    const val COOL = 3
    const val ACCENT = 4

    val COLORS = intArrayOf(
        0xFFF4F1EA.toInt(),
        0xFFE2A85C.toInt(),
        0xFFC85A52.toInt(),
        0xFFD5E6F5.toInt(),
        0,
    )

    val NAMES = intArrayOf(
        R.string.standby_white,
        R.string.standby_amber,
        R.string.standby_red,
        R.string.standby_cool,
        R.string.standby_accent,
    )

    val SHORT = intArrayOf(
        R.string.standby_white_short,
        R.string.standby_amber_short,
        R.string.standby_red_short,
        R.string.standby_cool_short,
        R.string.standby_accent,
    )

    fun color(index: Int): Int {
        val i = index.coerceIn(0, COLORS.lastIndex)
        return if (i == ACCENT) Accent.color else COLORS[i]
    }

    fun withAlpha(color: Int, alpha: Int) = (color and 0x00FFFFFF) or (alpha shl 24)
}
