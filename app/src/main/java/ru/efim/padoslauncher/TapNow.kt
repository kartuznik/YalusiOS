package ru.efim.padoslauncher

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatTextView

/**
 * Views whose click runs right as the finger is lifted. View posts its click, and by then the press feedback has
 * already asked for a frame, so the click waits for that frame and its result is a frame late. When post() is
 * refused, View performs the click at once.
 */
class TapCard @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    private var lifting = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        lifting = event.actionMasked == MotionEvent.ACTION_UP
        return super.onTouchEvent(event).also { lifting = false }
    }

    override fun post(action: Runnable?) = if (lifting) false else super.post(action)
}

/** The same for a text button; see [TapCard]. */
class TapText @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : AppCompatTextView(context, attrs) {
    private var lifting = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        lifting = event.actionMasked == MotionEvent.ACTION_UP
        return super.onTouchEvent(event).also { lifting = false }
    }

    override fun post(action: Runnable?) = if (lifting) false else super.post(action)
}
