package ru.efim.padoslauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import androidx.core.graphics.ColorUtils

/** iOS-style day range: a dim track for the week's span and a coloured segment for this day. */
class TempRangeBar(context: Context) : View(context) {

    private var lo = 0f
    private var hi = 0f
    private var spanLo = 0f
    private var spanHi = 1f
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val seg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    fun set(min: Double, max: Double, weekMin: Double, weekMax: Double) {
        lo = min.toFloat()
        hi = max.toFloat()
        spanLo = weekMin.toFloat()
        spanHi = maxOf(weekMax.toFloat(), spanLo + 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val w = width.toFloat()
        val r = h / 2
        box.set(0f, 0f, w, h)
        canvas.drawRoundRect(box, r, r, track)
        val a = (lo - spanLo) / (spanHi - spanLo) * w
        val b = ((hi - spanLo) / (spanHi - spanLo) * w).coerceAtLeast(a + h * 1.6f).coerceAtMost(w)
        box.set((b - h * 1.6f).coerceAtMost(a), 0f, b, h)
        seg.shader = LinearGradient(box.left, 0f, box.right, 0f, colorFor(lo), colorFor(hi), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(box, r, r, seg)
    }

    private fun colorFor(t: Float): Int {
        val stops = floatArrayOf(-15f, 0f, 15f, 30f)
        val colors = intArrayOf(0xFF5AC8FA.toInt(), 0xFF7BE0C4.toInt(), 0xFFFFD60A.toInt(), 0xFFFF9F0A.toInt())
        if (t <= stops.first()) return colors.first()
        for (i in 1 until stops.size) {
            if (t <= stops[i]) return ColorUtils.blendARGB(colors[i - 1], colors[i], (t - stops[i - 1]) / (stops[i] - stops[i - 1]))
        }
        return colors.last()
    }
}
