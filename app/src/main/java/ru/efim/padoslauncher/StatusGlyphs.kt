package ru.efim.padoslauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable

/**
 * iOS-like battery. The weather chip keeps the compact glyph.
 * The status bar uses [showPercentInside]: digits sit in the capsule, and a bolt is drawn while charging.
 */
class BatteryGlyph(
    context: Context,
    private val density: Float,
    private val showPercentInside: Boolean = false,
) : Drawable() {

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
    private val digits = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(context.resources.getFont(R.font.inter_medium), Typeface.BOLD)
        isFakeBoldText = true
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
        if (showPercentInside) drawInside(canvas) else drawCompact(canvas)
    }

    private fun drawCompact(canvas: Canvas) {
        val b = bounds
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
        fill.color = levelColor()
        if (inner.width() > 0f) canvas.drawRoundRect(inner, 1.6f * density, 1.6f * density, fill)

        if (charging) drawBolt(canvas, body.centerX(), body.centerY(), body.height() * 1.05f)
    }

    private fun drawInside(canvas: Canvas) {
        val b = bounds
        val capW = b.height() * 0.18f
        val capGap = 1.1f * density
        // Same capsule whether the cable is in or out, so the status icon does not jump.
        body.set(b.left.toFloat(), b.top.toFloat(), b.right - capW - capGap, b.bottom.toFloat())
        val r = body.height() * 0.34f
        fill.color = if (charging) 0x9948484C.toInt() else 0x66FFFFFF
        canvas.drawRoundRect(body, r, r, fill)
        cap.set(body.right + capGap, b.exactCenterY() - b.height() * 0.20f, body.right + capGap + capW, b.exactCenterY() + b.height() * 0.20f)
        fill.color = 0xE6FFFFFF.toInt()
        canvas.drawRoundRect(cap, capW / 2f, capW / 2f, fill)

        val inset = 1.1f * density
        val fillW = ((body.width() - inset * 2) * percent / 100f).coerceAtLeast(if (percent > 0) body.height() * 0.28f else 0f)
        if (fillW > 0f) {
            inner.set(body.left + inset, body.top + inset, (body.left + inset + fillW).coerceAtMost(body.right - inset), body.bottom - inset)
            fill.color = levelColor()
            canvas.drawRoundRect(inner, r - inset, r - inset, fill)
        }

        val label = percent.toString()
        val tight = charging && percent >= 100
        val boltH = body.height() * if (tight) 0.52f else 0.58f
        val boltW = boltH * 0.56f
        val gap = if (tight) 0.5f * density else 1.1f * density
        val pad = if (tight) 1.2f * density else 2.2f * density
        digits.textSize = body.height() * if (tight) 0.50f else 0.62f
        digits.textAlign = Paint.Align.LEFT
        var textW = digits.measureText(label)
        val room = body.width() - pad * 2f - if (charging) gap + boltW else 0f
        if (textW > room) {
            digits.textSize *= room / textW
            textW = digits.measureText(label)
        }
        val groupW = textW + if (charging) gap + boltW else 0f
        val textX = body.centerX() - groupW / 2f
        val covered = fillW > body.width() * 0.55f
        digits.color = if (!charging && percent > 20 && covered) 0xFF141416.toInt() else 0xFFFFFFFF.toInt()
        val y = body.centerY() - (digits.descent() + digits.ascent()) / 2f
        canvas.drawText(label, textX, y, digits)
        digits.textAlign = Paint.Align.CENTER

        if (charging) drawBolt(canvas, textX + textW + gap + boltW / 2f, body.centerY(), boltH, edged = false)
    }

    private fun levelColor() = when {
        charging -> 0xFF34C759.toInt()
        percent <= 20 -> 0xFFFF453A.toInt()
        else -> 0xFFFFFFFF.toInt()
    }

    private fun drawBolt(canvas: Canvas, cx: Float, cy: Float, h: Float, edged: Boolean = true) {
        val w = h * 0.6f
        val x = cx - w / 2
        val y = cy - h / 2
        bolt.reset()
        bolt.moveTo(x + w * 7f / 12, y)
        bolt.lineTo(x + w * 1.2f / 12, y + h * 11.6f / 20)
        bolt.lineTo(x + w * 5.4f / 12, y + h * 11.6f / 20)
        bolt.lineTo(x + w * 4.3f / 12, y + h)
        bolt.lineTo(x + w * 10.8f / 12, y + h * 7.6f / 20)
        bolt.lineTo(x + w * 6.6f / 12, y + h * 7.6f / 20)
        bolt.close()
        if (edged) canvas.drawPath(bolt, boltEdge)
        canvas.drawPath(bolt, boltPaint)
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
