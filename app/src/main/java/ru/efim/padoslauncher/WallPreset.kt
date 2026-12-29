package ru.efim.padoslauncher

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import kotlin.math.max

/** Built-in PadOS wallpaper: a dark base with two soft colour glows. Drawn by shaders, no bitmaps in the APK. */
class WallPreset(
    val id: String,
    val name: Int,
    val top: Int,
    val bottom: Int,
    val glowA: Int,
    val glowB: Int,
) {
    companion object {
        const val SYSTEM = "system"

        val ALL = listOf(
            WallPreset("dusk", R.string.wall_dusk, 0xFF1A1533.toInt(), 0xFF0E0C1C.toInt(), 0xFF6B3FA0.toInt(), 0xFFD0567E.toInt()),
            WallPreset("aurora", R.string.wall_aurora, 0xFF0A1C21.toInt(), 0xFF050F12.toInt(), 0xFF1E8C7A.toInt(), 0xFF3A6BD1.toInt()),
            WallPreset("ocean", R.string.wall_ocean, 0xFF0A1A30.toInt(), 0xFF040C18.toInt(), 0xFF1C4E8A.toInt(), 0xFF2AA7C9.toInt()),
            WallPreset("rose", R.string.wall_rose, 0xFF26161C.toInt(), 0xFF140B0F.toInt(), 0xFF8A3E5C.toInt(), 0xFFD98A7A.toInt()),
            WallPreset("graphite", R.string.wall_graphite, 0xFF1A1D20.toInt(), 0xFF0C0D0F.toInt(), 0xFF3A4048.toInt(), 0xFF5C6672.toInt()),
        )

        fun byId(id: String?): WallPreset? = ALL.firstOrNull { it.id == id }
    }
}

class WallPresetDrawable(private val preset: WallPreset) : Drawable() {
    private val base = Paint()
    private val glowA = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowB = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onBoundsChange(b: Rect) {
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val m = max(w, h)
        base.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(), preset.top, preset.bottom, Shader.TileMode.CLAMP)
        glowA.shader = RadialGradient(
            b.left + w * 0.22f, b.top + h * 0.28f, m * 0.55f,
            intArrayOf(alpha(preset.glowA, 0xC8), alpha(preset.glowA, 0x40), alpha(preset.glowA, 0)), floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        glowB.shader = RadialGradient(
            b.left + w * 0.84f, b.top + h * 0.82f, m * 0.5f,
            intArrayOf(alpha(preset.glowB, 0xB0), alpha(preset.glowB, 0x38), alpha(preset.glowB, 0)), floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    private fun alpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)

    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.drawRect(b, base)
        canvas.drawRect(b, glowA)
        canvas.drawRect(b, glowB)
    }

    override fun setAlpha(alpha: Int) {
        base.alpha = alpha
        glowA.alpha = alpha
        glowB.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE
}
