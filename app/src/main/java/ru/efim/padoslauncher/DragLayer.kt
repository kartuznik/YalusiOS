package ru.efim.padoslauncher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.RectF
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView

/**
 * The floating copy of a dragged icon, drawn in [overlay] (the activity root) above the clock, the info card,
 * the grid and the dock: inside the grid or the dock it would be clipped and covered by those siblings.
 * Grid and dock drags share it; one copy at a time, gone with [drop].
 */
class DragLayer(private val overlay: FrameLayout) {

    var view: ImageView? = null
        private set
    private var flight: ValueAnimator? = null
    private var flightEnd: (() -> Unit)? = null
    private val decelerate = DecelerateInterpolator()
    private val a = IntArray(2)
    private val b = IntArray(2)

    val active: Boolean get() = view != null
    val left: Float get() = view?.translationX ?: 0f
    val top: Float get() = view?.translationY ?: 0f

    /**
     * Snapshot of [box] placed over it and lifted a little. [minus] (the edit «−», which hangs past the box and
     * would be cut by the bitmap's edge) is hidden for the snapshot: the copy flies without it, as in iPadOS.
     */
    fun lift(box: View, minus: View?) {
        finish()
        drop()
        if (box.width == 0 || box.height == 0) return
        val rotation = box.rotation
        val shown = minus?.visibility ?: View.GONE
        box.rotation = 0f
        minus?.visibility = View.INVISIBLE
        val bmp = Bitmap.createBitmap(box.width, box.height, Bitmap.Config.ARGB_8888)
        box.draw(Canvas(bmp))
        minus?.visibility = shown
        box.rotation = rotation
        val copy = ImageView(overlay.context).apply {
            setImageBitmap(bmp)
            elevation = 24 * resources.displayMetrics.density
            pivotX = box.width / 2f
            pivotY = box.height / 2f
        }
        val r = rectOf(box)
        copy.translationX = r.left
        copy.translationY = r.top
        overlay.addView(copy, FrameLayout.LayoutParams(box.width, box.height))
        view = copy
        copy.animate().scaleX(LIFT_SCALE).scaleY(LIFT_SCALE).setDuration(120).start()
    }

    fun moveTo(left: Float, top: Float) {
        val copy = view ?: return
        copy.translationX = left
        copy.translationY = top
    }

    /** Window point → overlay coordinates. */
    fun toOverlay(x: Float, y: Float): PointF {
        overlay.getLocationInWindow(b)
        return PointF(x - b[0], y - b[1])
    }

    /** Centre of the copy in window coordinates. */
    fun centerInWindow(): PointF {
        val copy = view ?: return PointF()
        overlay.getLocationInWindow(b)
        val lp = copy.layoutParams
        return PointF(b[0] + copy.translationX + lp.width / 2f, b[1] + copy.translationY + lp.height / 2f)
    }

    /** [v]'s laid-out bounds in overlay coordinates; its own scale (a press spring) is undone. */
    fun rectOf(v: View): RectF {
        v.getLocationInWindow(a)
        overlay.getLocationInWindow(b)
        val cx = a[0] - b[0] + v.width * v.scaleX / 2f
        val cy = a[1] - b[1] + v.height * v.scaleY / 2f
        return RectF(cx - v.width / 2f, cy - v.height / 2f, cx + v.width / 2f, cy + v.height / 2f)
    }

    /**
     * Flies the copy onto [target] (overlay coordinates, read again every frame so a slot that is still opening
     * is followed), scaled to its width; [end] runs once it lands. Without a target the copy fades out.
     */
    fun flyTo(target: () -> RectF?, end: () -> Unit) {
        val copy = view ?: run { end(); return }
        finish()
        copy.animate().cancel()
        val w = copy.layoutParams.width.toFloat()
        val h = copy.layoutParams.height.toFloat()
        val x0 = copy.translationX
        val y0 = copy.translationY
        val s0 = copy.scaleX
        var last = target()
        val anim = ValueAnimator.ofFloat(0f, 1f).setDuration(FLY_MS)
        anim.interpolator = decelerate
        anim.addUpdateListener {
            val t = it.animatedValue as Float
            target()?.let { r -> last = r }
            val r = last
            if (r == null) {
                copy.alpha = 1f - t
                return@addUpdateListener
            }
            copy.translationX = x0 + (r.centerX() - w / 2f - x0) * t
            copy.translationY = y0 + (r.centerY() - h / 2f - y0) * t
            val s = s0 + (r.width() / w - s0) * t
            copy.scaleX = s
            copy.scaleY = s
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (flight !== animation) return
                flight = null
                val done = flightEnd
                flightEnd = null
                done?.invoke()
            }
        })
        flight = anim
        flightEnd = end
        anim.start()
    }

    /** Lands a running flight at once; its end action runs. */
    fun finish() {
        flight?.end()
    }

    /** Removes the copy; a running flight is dropped without its end action. */
    fun drop() {
        flight?.let {
            flight = null
            flightEnd = null
            it.cancel()
        }
        view?.let {
            it.animate().cancel()
            overlay.removeView(it)
        }
        view = null
    }

    private companion object {
        const val LIFT_SCALE = 1.08f
        const val FLY_MS = 200L
    }
}
