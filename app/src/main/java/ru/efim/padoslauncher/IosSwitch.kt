package ru.efim.padoslauncher

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator

/** 51×31dp iOS switch: green (or accent) track when on, white knob with a soft shadow. Tap toggles. */
class IosSwitch @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var onChange: ((Boolean) -> Unit)? = null

    var checked = false
        private set

    private var pos = 0f
    private var anim: ValueAnimator? = null
    private val density = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        setShadowLayer(2f * density, 0f, 1f * density, 0x40000000)
    }
    private val box = RectF()
    private val argb = ArgbEvaluator()

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        isClickable = true
        setOnClickListener {
            setChecked(!checked, animate = true)
            Haptics.tick(context)
            onChange?.invoke(checked)
        }
    }

    fun setChecked(value: Boolean, animate: Boolean) {
        checked = value
        anim?.cancel()
        val end = if (value) 1f else 0f
        if (!animate) {
            pos = end
            invalidate()
            return
        }
        anim = ValueAnimator.ofFloat(pos, end).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                pos = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension((51 * density).toInt(), (31 * density).toInt())

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        box.set(0f, 0f, w, h)
        track.color = argb.evaluate(pos, OFF, Accent.switchOn) as Int
        canvas.drawRoundRect(box, h / 2, h / 2, track)
        val r = h / 2 - 2 * density
        val cx = h / 2 + (w - h) * pos
        canvas.drawCircle(cx, h / 2, r, knob)
    }

    private companion object {
        const val OFF = 0x40FFFFFF
    }
}
