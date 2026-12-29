package ru.efim.padoslauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewOutlineProvider
import kotlin.random.Random

/**
 * Live glass: the blurred wallpaper fragment under the surface ([Backdrop]), then a vertical tint gradient,
 * soft top sheen, tiled grain, 1dp top highlight and a hairline border. Without wallpaper access the tint
 * is nearly opaque, as in v1.4. Shaders are rebuilt on bounds change and when the backdrop or tone changes.
 */
class GlassDrawable private constructor(
    private val radius: Float,
    private val kind: Int,
    private val hairline: Float,
) : Drawable() {

    private val backdrop = BackdropPainter(this)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = BitmapShader(grain, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x2EFFFFFF
        strokeWidth = hairline
    }
    private val highlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = hairline
    }
    private val paints = arrayOf(fill, sheen, grainPaint, stroke, highlight)
    private val box = RectF()
    private val edge = RectF()
    private var builtStamp = -1

    override fun onBoundsChange(bounds: Rect) {
        box.set(bounds)
        val half = hairline / 2
        edge.set(box.left + half, box.top + half, box.right - half, box.bottom - half)
        rebuild()
    }

    private fun rebuild() {
        builtStamp = stamp()
        val (top, bottom) = tint(if (kind == KIND_PANEL) PANEL else LIGHT)
        fill.shader = LinearGradient(0f, box.top, 0f, box.bottom, top, bottom, Shader.TileMode.CLAMP)
        val sheenColor = if (level == LEVEL_LIGHTER) 0x40FFFFFF else 0x33FFFFFF
        sheen.shader = LinearGradient(0f, box.top, 0f, box.top + box.height() * 0.55f, sheenColor, 0, Shader.TileMode.CLAMP)
        highlight.shader = LinearGradient(
            box.left + radius, 0f, box.right - radius, 0f,
            intArrayOf(0, HIGHLIGHT, HIGHLIGHT, 0), floatArrayOf(0f, 0.2f, 0.8f, 1f), Shader.TileMode.CLAMP,
        )
    }

    override fun draw(canvas: Canvas) {
        if (builtStamp != stamp()) rebuild()
        val r = radius.coerceAtMost(box.height() / 2)
        backdrop.prepare()?.let { canvas.drawRoundRect(box, r, r, it) }
        canvas.drawRoundRect(box, r, r, fill)
        canvas.drawRoundRect(box, r, r, sheen)
        canvas.drawRoundRect(box, r, r, grainPaint)
        canvas.drawRoundRect(edge, r, r, stroke)
        // A circle has no flat top, so the straight highlight would stick out past the rim.
        if (box.width() > r * 2f + hairline * 2f) {
            val y = box.top + hairline * 1.5f
            canvas.drawLine(box.left + r, y, box.right - r, y, highlight)
        }
    }

    override fun setAlpha(alpha: Int) {
        paints.forEach { it.alpha = alpha }
        backdrop.setAlpha(alpha)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paints.forEach { it.colorFilter = colorFilter }
        invalidateSelf()
    }

    /** Отпускает слушатель фона. Нужен, когда drawable снимают с view или заменяют другим. */
    fun detach() = backdrop.detach()

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        private const val GRAIN_SIZE = 128
        private const val GRAIN_ALPHA = 9 // ≈3.5 %
        private const val HIGHLIGHT = 0x52FFFFFF
        private const val KIND_LIGHT = 0
        private const val KIND_PANEL = 1

        /** One shared 128×128 noise tile (64 KB) for every glass surface. */
        private val grain: Bitmap by lazy {
            val rnd = Random(7)
            val px = IntArray(GRAIN_SIZE * GRAIN_SIZE) {
                val v = rnd.nextInt(256)
                (GRAIN_ALPHA shl 24) or (v shl 16) or (v shl 8) or v
            }
            Bitmap.createBitmap(px, GRAIN_SIZE, GRAIN_SIZE, Bitmap.Config.ARGB_8888)
        }

        private fun dp(context: Context, v: Float) = v * context.resources.displayMetrics.density

        const val LEVEL_DARKER = 0
        const val LEVEL_STANDARD = 1
        const val LEVEL_LIGHTER = 2

        const val TONE_NEUTRAL = 0
        const val TONE_WARM = 1
        const val TONE_FRESH = 2

        /** «Яркость стекла» from PadOS settings; drawables pick a change up on their next draw. */
        var level: Int = LEVEL_STANDARD
            set(value) {
                if (field != value) {
                    field = value
                    levelVersion++
                }
            }
        private var levelVersion = 0

        /** Evening / day tint shift; drawables pick a change up on their next draw. */
        var tone: Int = TONE_NEUTRAL
            set(value) {
                if (field != value) {
                    field = value
                    toneVersion++
                }
            }
        private var toneVersion = 0

        private fun stamp() = (toneVersion * 31 + levelVersion) * 31 + Backdrop.version

        /** Tables per level: [opaque fallback, over the blurred wallpaper]. */
        private class Tints(val opaque: Array<Pair<Int, Int>>, val blurred: Array<Pair<Int, Int>>)

        private val LIGHT = Tints(
            arrayOf(
                0xDC1E2329.toInt() to 0xE614171A.toInt(),
                0xC42A3038.toInt() to 0xD41C2127.toInt(),
                0xB8363D46.toInt() to 0xC8272C33.toInt(),
            ),
            arrayOf(
                0xA81E2329.toInt() to 0xB814171A.toInt(),
                0x8C2A3038.toInt() to 0xA01C2127.toInt(),
                0x70363D46 to 0x84272C33.toInt(),
            ),
        )
        private val PANEL = Tints(
            arrayOf(
                0xF21E2329.toInt() to 0xFA14171A.toInt(),
                0xEA2A3038.toInt() to 0xF51C2127.toInt(),
                0xE8363D46.toInt() to 0xF2272C33.toInt(),
            ),
            arrayOf(
                0xD21E2329.toInt() to 0xE014171A.toInt(),
                0xB42A3038.toInt() to 0xC81C2127.toInt(),
                0xA8363D46.toInt() to 0xBC272C33.toInt(),
            ),
        )
        private val FOLDER = Tints(
            arrayOf(
                0x70262B31 to 0x80161A1E.toInt(),
                0x5C3A414A to 0x6E22272E,
                0x5C4A525C to 0x6A2E343B,
            ),
            arrayOf(
                0x60262B31 to 0x70161A1E,
                0x483A414A to 0x5A22272E,
                0x404A525C to 0x522E343B,
            ),
        )

        private fun tint(t: Tints): Pair<Int, Int> {
            val table = if (Backdrop.current != null) t.blurred else t.opaque
            val (top, bottom) = table[level.coerceIn(LEVEL_DARKER, LEVEL_LIGHTER)]
            return toned(top) to toned(bottom)
        }

        /** Warm adds a little amber, fresh a little blue; alpha stays. */
        private fun toned(c: Int): Int {
            val (dr, dg, db) = when (tone) {
                TONE_WARM -> Triple(9, 4, -4)
                TONE_FRESH -> Triple(-2, 1, 6)
                else -> return c
            }
            val r = ((c shr 16 and 0xFF) + dr).coerceIn(0, 255)
            val g = ((c shr 8 and 0xFF) + dg).coerceIn(0, 255)
            val b = ((c and 0xFF) + db).coerceIn(0, 255)
            return (c and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }

        fun folderTint(): Pair<Int, Int> = tint(FOLDER)

        /** Current folder stamp; folder tiles rebuild their tint when it changes. */
        fun styleStamp() = stamp()

        /** The one light glass used by every surface (dock, card, pill, App Library). */
        fun light(context: Context, radiusDp: Float) = make(context, radiusDp, KIND_LIGHT)

        /** Denser tint: overlays that sit on top of the card and must stay readable. */
        fun panel(context: Context, radiusDp: Float) = make(context, radiusDp, KIND_PANEL)

        private fun make(context: Context, radiusDp: Float, kind: Int) =
            GlassDrawable(radius = dp(context, radiusDp), kind = kind, hairline = dp(context, 1f))

        /** Clips [view]'s children to the glass corners, so scrolled rows never cross the rounded edge. */
        fun clip(view: View, radiusDp: Float) {
            val r = dp(view.context, radiusDp)
            view.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) =
                    outline.setRoundRect(0, 0, v.width, v.height, r.coerceAtMost(v.height / 2f))
            }
            view.clipToOutline = true
        }
    }
}
