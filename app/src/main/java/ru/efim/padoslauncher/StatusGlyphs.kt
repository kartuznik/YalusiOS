package ru.efim.padoslauncher

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * iOS-like battery: outline + cap, fill by level (red ≤ 20 %, green while charging) and a bolt while charging.
 * Draws into its bounds; the weather chip and the status bar share it.
 */
class BatteryGlyph(private val density: Float) : Drawable() {

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
        color = 0xD9FFFFFF.toInt()
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boltPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val boltEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        strokeJoin = Paint.Join.ROUND
        color = 0x66000000
    }
    private val body = RectF()
    private val inner = RectF()
    private val cap = RectF()
    private val bolt = Path()

    var percent = 0
        private set
    var charging = false
        private set

    fun set(percent: Int, charging: Boolean) {
        val p = percent.coerceIn(0, 100)
        if (p == this.percent && charging == this.charging) return
        this.percent = p
        this.charging = charging
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val capW = 1.6f * density
        val half = stroke.strokeWidth / 2
        body.set(b.left + half, b.top + half, b.right - capW - 0.6f * density - half, b.bottom - half)
        val r = 3f * density
        canvas.drawRoundRect(body, r, r, stroke)
        cap.set(b.right - capW, b.exactCenterY() - b.height() * 0.18f, b.right.toFloat(), b.exactCenterY() + b.height() * 0.18f)
        fill.color = 0x99FFFFFF.toInt()
        canvas.drawRoundRect(cap, capW / 2, capW / 2, fill)

        val gap = 1.6f * density
        inner.set(body.left + gap, body.top + gap, body.right - gap, body.bottom - gap)
        inner.right = inner.left + (inner.width() * percent / 100f).coerceAtLeast(if (percent > 0) 1.5f * density else 0f)
        fill.color = when {
            charging -> 0xFF34C759.toInt()
            percent <= 20 -> 0xFFFF453A.toInt()
            else -> 0xFFFFFFFF.toInt()
        }
        if (inner.width() > 0f) canvas.drawRoundRect(inner, 1.6f * density, 1.6f * density, fill)

        if (charging) {
            // Bolt in a 12×20 box centred on the body.
            val h = body.height() * 1.05f
            val w = h * 0.6f
            val x = body.centerX() - w / 2
            val y = body.centerY() - h / 2
            bolt.reset()
            bolt.moveTo(x + w * 7f / 12, y)
            bolt.lineTo(x + w * 1.2f / 12, y + h * 11.6f / 20)
            bolt.lineTo(x + w * 5.4f / 12, y + h * 11.6f / 20)
            bolt.lineTo(x + w * 4.3f / 12, y + h)
            bolt.lineTo(x + w * 10.8f / 12, y + h * 7.6f / 20)
            bolt.lineTo(x + w * 6.6f / 12, y + h * 7.6f / 20)
            bolt.close()
            canvas.drawPath(bolt, boltEdge)
            canvas.drawPath(bolt, boltPaint)
        }
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Wi-Fi fan: a dot and two arcs, the ones above [bars] dimmed; -1 hides it. */
class WifiGlyph(private val density: Float) : Drawable() {

    private val on = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0xFFFFFFFF.toInt()
    }
    private val off = Paint(on).apply { color = 0x4DFFFFFF }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val oval = RectF()

    var bars = -1
        private set

    /** 0..3, -1 = not connected. */
    fun set(bars: Int) {
        if (bars == this.bars) return
        this.bars = bars
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        if (bars < 0) return
        val b = bounds
        val cx = b.exactCenterX()
        val bottom = b.bottom - 0.6f * density
        val stroke = b.height() * 0.15f
        on.strokeWidth = stroke
        off.strokeWidth = stroke
        val step = (b.height() - stroke) / 3.2f
        dot.color = if (bars >= 1) on.color else off.color
        canvas.drawCircle(cx, bottom - stroke * 0.7f, stroke * 0.85f, dot)
        for (i in 1..2) {
            val r = step * (i + 0.45f)
            oval.set(cx - r, bottom - stroke * 0.7f - r, cx + r, bottom - stroke * 0.7f + r)
            canvas.drawArc(oval, 225f, 90f, false, if (bars >= i + 1) on else off)
        }
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
