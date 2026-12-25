package ru.efim.padoslauncher

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

object Squircle {
    private const val N = 5.0
    private const val POINTS = 96

    /** iOS-like squircle |x|^n + |y|^n = 1 (n = 5) inside a [size]×[size] box at the origin. */
    fun path(size: Float, out: Path = Path()): Path {
        val h = size / 2
        out.reset()
        for (i in 0 until POINTS) {
            val t = 2.0 * Math.PI * i / POINTS
            val c = cos(t)
            val sn = sin(t)
            val x = (h + h * sign(c) * abs(c).pow(2.0 / N)).toFloat()
            val y = (h + h * sign(sn) * abs(sn).pow(2.0 / N)).toFloat()
            if (i == 0) out.moveTo(x, y) else out.lineTo(x, y)
        }
        out.close()
        return out
    }
}

/** Folder tile: frosted squircle over the blurred wallpaper, tinted by the current glass level and tone. */
class SquircleGlassDrawable : Drawable() {
    private val path = Path()
    private val backdrop = BackdropPainter(this)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x40FFFFFF
    }
    private var builtStamp = -1

    override fun onBoundsChange(bounds: Rect) {
        val s = bounds.width().toFloat()
        Squircle.path(s, path)
        path.offset(bounds.left.toFloat(), bounds.top.toFloat())
        sheen.shader = LinearGradient(0f, bounds.top.toFloat(), 0f, bounds.bottom.toFloat(), 0x40FFFFFF, 0x14FFFFFF, Shader.TileMode.CLAMP)
        stroke.strokeWidth = (s / 64f).coerceAtLeast(1f)
        rebuildTint()
    }

    private fun rebuildTint() {
        builtStamp = GlassDrawable.styleStamp()
        val (top, bottom) = GlassDrawable.folderTint()
        fill.shader = LinearGradient(0f, bounds.top.toFloat(), 0f, bounds.bottom.toFloat(), top, bottom, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        if (builtStamp != GlassDrawable.styleStamp()) rebuildTint()
        backdrop.prepare()?.let { canvas.drawPath(path, it) }
        canvas.drawPath(path, fill)
        canvas.drawPath(path, sheen)
        canvas.drawPath(path, stroke)
    }

    override fun setAlpha(alpha: Int) {
        fill.alpha = alpha
        sheen.alpha = alpha
        stroke.alpha = alpha
        backdrop.setAlpha(alpha)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fill.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
