package ru.efim.padoslauncher

import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.hypot

/**
 * iPadOS long press in two steps, on its own timers (the system long-press timeout is 400 ms on this tablet):
 * a still hold of [MENU_MS] opens the context menu ([onMenu]); holding [EDIT_MS] longer, or moving past the
 * touch slop once the menu is up, goes straight to edit mode ([onEdit], `moved` = start dragging right away).
 *
 * The owner feeds [down] on ACTION_DOWN and every later event to [handle]. Once the menu is up the view no
 * longer sees the gesture as a tap. TalkBack's long-click opens the menu.
 */
class TwoPhasePress(
    private val view: View,
    private val onMenu: () -> Unit,
    private val onEdit: (moved: Boolean) -> Unit,
) {
    private val slop = ViewConfiguration.get(view.context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f

    var phase = IDLE
        private set

    private val menuStep = Runnable {
        phase = MENU
        cancelTap()
        Haptics.longPress(view.context)
        onMenu()
        view.postDelayed(editStep, EDIT_MS)
    }

    private val editStep = Runnable { edit(moved = false) }

    init {
        view.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK)
            }

            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (action != AccessibilityNodeInfo.ACTION_LONG_CLICK) return super.performAccessibilityAction(host, action, args)
                onMenu()
                return true
            }
        }
    }

    fun down(e: MotionEvent) {
        reset()
        downX = e.rawX
        downY = e.rawY
        view.postDelayed(menuStep, MENU_MS)
    }

    /** True when the event belongs to the long press and must not reach the view's own click handling. */
    fun handle(e: MotionEvent): Boolean {
        val mine = phase != IDLE
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (hypot(e.rawX - downX, e.rawY - downY) > slop) {
                when (phase) {
                    IDLE -> view.removeCallbacks(menuStep)
                    MENU -> edit(moved = true)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> reset()
        }
        return mine
    }

    private fun edit(moved: Boolean) {
        view.removeCallbacks(editStep)
        if (phase != MENU) return
        phase = EDIT
        onEdit(moved)
    }

    private fun reset() {
        view.removeCallbacks(menuStep)
        view.removeCallbacks(editStep)
        phase = IDLE
    }

    /** Ends the view's pressed / tap tracking, so lifting the finger after the menu opened launches nothing. */
    private fun cancelTap() {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        view.onTouchEvent(cancel)
        cancel.recycle()
    }

    companion object {
        const val MENU_MS = 470L
        const val EDIT_MS = 460L
        const val IDLE = 0
        const val MENU = 1
        const val EDIT = 2
    }
}
