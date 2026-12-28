package ru.efim.padoslauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/** Outlined charging battery: dark glass, inset green gradient, top gloss and a small nub. */
class ChargeBatteryView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x85181C20.toInt() }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
        color = 0x75FFFFFF
    }
    private val nubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x75FFFFFF }
    private val body = RectF()
    private val inner = RectF()
    private val fill = RectF()
    private val rim = RectF()
    private val nub = RectF()
    private val clip = Path()
    private val nubPath = Path()
    private val nubRadii = FloatArray(8)

    var percent: Int = 0
        set(value) {
            field = value.coerceIn(0, 100)
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val bodyW = 122f * density
        val bodyH = 54f * density
        val nubW = 6f * density
        val nubH = 19f * density
        val gap = 3.5f * density
        val radius = 14f * density
        val pad = 5f * density
        val fillRadius = 9f * density
        val left = (width - (bodyW + gap + nubW)) / 2f
        val top = (height - bodyH) / 2f
        body.set(left, top, left + bodyW, top + bodyH)
        canvas.drawRoundRect(body, radius, radius, bodyPaint)

        inner.set(body.left + pad, body.top + pad, body.right - pad, body.bottom - pad)
        val fillW = inner.width() * percent / 100f
        if (fillW > 0f) {
            fill.set(inner.left, inner.top, inner.left + fillW, inner.bottom)
            clip.reset()
            clip.addRoundRect(inner, fillRadius, fillRadius, Path.Direction.CW)
            fillPaint.shader = LinearGradient(
                0f, inner.top, 0f, inner.bottom,
                intArrayOf(0xFF42DC66.toInt(), 0xFF2EC452.toInt(), 0xFF25AE47.toInt()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
            glossPaint.shader = LinearGradient(
                0f, inner.top, 0f, inner.top + inner.height() * 0.35f,
                0x2AFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP,
            )
            canvas.save()
            canvas.clipPath(clip)
            canvas.clipRect(fill)
            canvas.drawRect(fill, fillPaint)
            canvas.drawRect(inner.left, inner.top, inner.right, inner.top + inner.height() * 0.35f, glossPaint)
            canvas.restore()
        }

        val half = rimPaint.strokeWidth / 2f
        rim.set(body.left + half, body.top + half, body.right - half, body.bottom - half)
        canvas.drawRoundRect(rim, radius - half, radius - half, rimPaint)

        val nubTop = top + (bodyH - nubH) / 2f
        val nubLeft = body.right + gap
        nub.set(nubLeft, nubTop, nubLeft + nubW, nubTop + nubH)
        val dome = 4f * density
        nubRadii[0] = 0f
        nubRadii[1] = 0f
        nubRadii[2] = dome
        nubRadii[3] = dome
        nubRadii[4] = dome
        nubRadii[5] = dome
        nubRadii[6] = 0f
        nubRadii[7] = 0f
        nubPath.reset()
        nubPath.addRoundRect(nub, nubRadii, Path.Direction.CW)
        canvas.drawPath(nubPath, nubPaint)
    }
}
