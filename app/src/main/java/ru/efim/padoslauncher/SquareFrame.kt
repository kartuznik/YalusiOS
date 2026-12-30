package ru.efim.padoslauncher

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/** Square tile: height follows the measured width, so category icons stay inside. */
class SquareFrame @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    var maxSide = Int.MAX_VALUE

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(suggestedMinimumWidth)
        val side = minOf(width, maxSide).coerceAtLeast(1)
        val spec = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
        super.onMeasure(spec, spec)
        setMeasuredDimension(side, side)
    }
}
