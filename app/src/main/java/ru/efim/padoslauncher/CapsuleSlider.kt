package ru.efim.padoslauncher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/** iPadOS-style capsule slider: translucent track, white fill clipped to the capsule, glyph on the left. */
class CapsuleSlider @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var max: Int = 100
        set(value) {
            field = value.coerceAtLeast(1)
            invalidate()
        }

    var value: Int = 0
        set(v) {
            val c = v.coerceIn(0, max)
            if (field != c) {
                field = c
                invalidate()
            }
        }

    var icon: Drawable? = null
        set(d) {
            field = d
            invalidate()
        }

    /** Called with the new value on every change while the user drags; keep it cheap. */
    var onChange: ((Int) -> Unit)? = null

    /** Called once with the final value when the finger lifts. */
    var onRelease: ((Int) -> Unit)? = null

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x2EFFFFFF }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFFFFF.toInt() }
    private val box = RectF()
    private val clip = Path()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        box.set(0f, 0f, w.toFloat(), h.toFloat())
        clip.reset()
        clip.addRoundRect(box, h / 2f, h / 2f, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        canvas.drawRoundRect(box, h / 2, h / 2, track)
        // The fill never shrinks below a circle, so the dark glyph always sits on white.
        val fw = h + (width - h) * value / max
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawRect(0f, 0f, fw, h, fill)
        canvas.restore()
        icon?.let {
            val s = (h * 0.46f).toInt()
            val l = ((h - s) / 2).toInt()
            it.setBounds(l, l, l + s, l + s)
            it.draw(canvas)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                update(e.x)
            }
            MotionEvent.ACTION_MOVE -> update(e.x)
            MotionEvent.ACTION_UP -> {
                update(e.x)
                onRelease?.invoke(value)
            }
            MotionEvent.ACTION_CANCEL -> onRelease?.invoke(value)
        }
        return true
    }

    private fun update(x: Float) {
        val h = height.toFloat()
        val frac = ((x - h / 2) / (width - h)).coerceIn(0f, 1f)
        val v = Math.round(frac * max)
        if (v != value) {
            value = v
            onChange?.invoke(v)
        }
    }
}
