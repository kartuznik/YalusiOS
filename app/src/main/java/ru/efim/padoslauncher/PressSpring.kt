package ru.efim.padoslauncher

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator

/**
 * iPadOS-style press feedback: [target] shrinks to [pressed] on touch and springs back on release.
 * For icons the target is the inner icon, never the touch view, so long-press detection keeps stable coordinates.
 */
object PressSpring {

    const val ICON = 0.93f
    const val TILE = 0.96f
    const val BUTTON = 0.86f
    private val overshoot = OvershootInterpolator(2.5f)

    /** Springs [target] back while the finger is still down (the context menu just opened over it). */
    fun release(target: View) {
        target.animate().scaleX(1f).scaleY(1f).setDuration(130).setInterpolator(overshoot).start()
    }

    /** [onTouch] sees every event first; returning true consumes it (used to start drags in edit mode). */
    @SuppressLint("ClickableViewAccessibility")
    fun attach(
        touch: View,
        target: View,
        pressed: Float = ICON,
        onTouch: ((MotionEvent) -> Boolean)? = null,
        onLongPress: (() -> Unit)? = null,
    ) {
        touch.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    target.animate().scaleX(pressed).scaleY(pressed).setDuration(90).setInterpolator(null).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> release(target)
            }
            onTouch?.invoke(e) ?: false
        }
        if (onLongPress != null) {
            touch.isHapticFeedbackEnabled = false
            touch.setOnLongClickListener {
                Haptics.longPress(it.context)
                onLongPress()
                true
            }
        }
    }
}
