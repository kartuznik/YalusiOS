package ru.efim.padoslauncher

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.recyclerview.widget.RecyclerView

/**
 * wrap_content RecyclerView that stops growing at [maxHeightPx] and scrolls beyond it.
 * While its rows are moving, [holdHeightPx] keeps it from getting shorter.
 */
class MaxHeightRecyclerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : RecyclerView(context, attrs) {

    var maxHeightPx = Int.MAX_VALUE
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    var holdHeightPx = 0
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    /** A finger is on the list. */
    var touching = false
        private set
    var onTouchEnd: (() -> Unit)? = null

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) touching = true
        val handled = super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            touching = false
            onTouchEnd?.invoke()
        }
        return handled
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        super.onMeasure(widthSpec, heightSpec)
        if (measuredHeight > maxHeightPx) {
            super.onMeasure(widthSpec, View.MeasureSpec.makeMeasureSpec(maxHeightPx, View.MeasureSpec.EXACTLY))
        } else if (measuredHeight < holdHeightPx) {
            super.onMeasure(widthSpec, View.MeasureSpec.makeMeasureSpec(holdHeightPx, View.MeasureSpec.EXACTLY))
        }
    }
}
