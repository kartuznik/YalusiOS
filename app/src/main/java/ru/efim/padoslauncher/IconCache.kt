package ru.efim.padoslauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.TransitionDrawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * Renders every app icon into one uniform squircle tile with a soft drop shadow and keeps the results
 * in a small LRU cache. The shadow is baked once, so drawing costs nothing extra afterwards.
 *
 * Full-bleed icons are cropped to fill the tile (no dark frame), round or transparent-edged icons get
 * their border colour as the base, and small transparent glyphs sit on a light neutral plate.
 * Output bitmaps are [sizePx] + 2 × [shadowPx]; views reserve the same margin.
 */
class IconCache(
    private val context: Context,
    private val sizePx: Int,
    private val shadowPx: Int,
    private val insetPx: Int,
) {

    private val squircle: Path = Squircle.path(sizePx.toFloat())

    private val cache = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val executor = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    /** «Тёмные иконки»: [STYLE_OFF], [STYLE_SOFT] or [STYLE_TINTED] (uses [tintColor]). Changing either clears the cache. */
    @Volatile
    var style = STYLE_OFF
        set(value) {
            if (field != value) {
                field = value
                clear()
            }
        }
    @Volatile
    var tintColor = 0xFF0A84FF.toInt()
        set(value) {
            if (field != value) {
                field = value
                if (style == STYLE_TINTED) clear()
            }
        }

    fun load(app: AppInfo, target: ImageView) {
        val key = app.component.flattenToShortString()
        target.tag = key
        cache.get(key)?.let { target.setImageBitmap(it); return }
        target.setImageDrawable(null)
        fetch(app, key) { if (target.tag == key) target.setImageBitmap(it) }
    }

    /** Renders [app] into the cache ahead of the first bind, without creating a view. */
    fun warm(app: AppInfo) {
        val key = app.component.flattenToShortString()
        if (cache.get(key) != null) return
        fetch(app, key) { }
    }

    /**
     * After a style or tint change: every icon view under [root] (tagged by [load]) is rendered again and
     * crossfades from the old picture, so nothing blinks empty. [resolve] maps a cache key back to its app.
     */
    fun refreshShown(root: View, resolve: (String) -> AppInfo?) {
        if (root is ImageView) {
            val key = root.tag as? String ?: return
            val app = resolve(key) ?: return
            val old = root.drawable
            fetch(app, key) { if (root.tag == key) crossfade(root, old, it) }
        } else if (root is ViewGroup) {
            for (i in 0 until root.childCount) refreshShown(root.getChildAt(i), resolve)
        }
    }

    /**
     * A refresh that lands while the previous fade still runs would nest one TransitionDrawable in another;
     * the fade starts from the previous one's final picture instead.
     */
    private fun crossfade(target: ImageView, old: Drawable?, bmp: Bitmap) {
        val from = (target.drawable ?: old).let { if (it is TransitionDrawable) it.getDrawable(it.numberOfLayers - 1) else it }
        if (from == null || !target.isShown) {
            target.setImageBitmap(bmp)
            return
        }
        val fade = TransitionDrawable(arrayOf(from, BitmapDrawable(target.resources, bmp))).apply { isCrossFadeEnabled = true }
        target.setImageDrawable(fade)
        fade.startTransition(FADE_MS)
        // Drop the old bitmap once the fade is over.
        target.postDelayed({ if (target.drawable === fade) target.setImageBitmap(bmp) }, FADE_MS + 40L)
    }

    private fun fetch(app: AppInfo, key: String, onReady: (Bitmap) -> Unit) {
        cache.get(key)?.let { onReady(it); return }
        val gen = generation
        val styleNow = style
        val tintNow = tintColor
        executor.execute {
            val bmp = try {
                render(context.packageManager.getActivityIcon(app.component), styleNow, tintNow)
            } catch (e: Exception) {
                null
            }
            main.post {
                // Старое поколение на экран не попадает: если стиль сменился, догружается актуальная иконка.
                if (gen != generation) {
                    fetch(app, key, onReady)
                    return@post
                }
                if (bmp != null) {
                    cache.put(key, bmp)
                    onReady(bmp)
                }
            }
        }
    }

    fun evictPackage(pkg: String) {
        cache.snapshot().keys.filter { it.startsWith("$pkg/") }.forEach { cache.remove(it) }
    }

    fun trimHalf() = cache.trimToSize(cache.maxSize() / 2)

    @Volatile
    private var generation = 0

    fun clear() {
        generation++
        cache.evictAll()
    }

    private fun render(d: Drawable, style: Int, tintColor: Int): Bitmap {
        val s = sizePx
        val raw = rasterize(d, s)
        val px = IntArray(s * s)
        raw.getPixels(px, 0, s, 0, 0, s, s)

        var minX = s
        var minY = s
        var maxX = -1
        var maxY = -1
        for (y in 0 until s) {
            for (x in 0 until s) {
                if (Color.alpha(px[y * s + x]) >= ALPHA_MIN) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }

        val tile = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(tile)
        if (maxX < 0) {
            c.drawColor(GLYPH_PLATE)
        } else {
            val bw = (maxX - minX + 1).toFloat()
            val bh = (maxY - minY + 1).toFloat()
            val src = Rect(minX, minY, maxX + 1, maxY + 1)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            if (bw >= s * FILL_RATIO && bh >= s * FILL_RATIO) {
                // Full-bleed or round icon: cover the whole tile, border colour fills any transparent edge.
                c.drawColor(borderColor(px, s))
                val scale = max(s / bw, s / bh)
                val dw = bw * scale
                val dh = bh * scale
                c.drawBitmap(raw, src, RectF((s - dw) / 2, (s - dh) / 2, (s + dw) / 2, (s + dh) / 2), paint)
            } else {
                // Small or transparent glyph: light neutral plate with a thin inset, contained (no distortion).
                c.drawColor(GLYPH_PLATE)
                val avail = s - 2f * insetPx
                val scale = min(avail / bw, avail / bh)
                val dw = bw * scale
                val dh = bh * scale
                c.drawBitmap(raw, src, RectF((s - dw) / 2, (s - dh) / 2, (s + dw) / 2, (s + dh) / 2), paint)
            }
        }
        raw.recycle()
        if (style != STYLE_OFF) restyle(tile, style, tintColor)

        val pad = shadowPx.toFloat()
        val out = Bitmap.createBitmap(s + 2 * shadowPx, s + 2 * shadowPx, Bitmap.Config.ARGB_8888)
        val c2 = Canvas(out)
        c2.translate(pad, pad)
        // Transparent fill with a translucent shadow colour: only the soft shadow lands on the bitmap.
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.TRANSPARENT
            setShadowLayer(pad * 0.65f, 0f, pad * 0.3f, SHADOW)
        }
        c2.drawPath(squircle, shadow)
        val mask = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(tile, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        c2.drawPath(squircle, mask)
        tile.recycle()
        return out
    }

    private fun rasterize(d: Drawable, s: Int): Bitmap {
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (d is AdaptiveIconDrawable) {
            // Adaptive layers are 108dp with only the inner 72dp visible, so draw them 1.5x larger.
            val pad = s / 4
            d.background?.apply { setBounds(-pad, -pad, s + pad, s + pad); draw(c) }
            d.foreground?.apply { setBounds(-pad, -pad, s + pad, s + pad); draw(c) }
        } else {
            d.setBounds(0, 0, s, s)
            d.draw(c)
        }
        return bmp
    }

    /**
     * Soft: light, low-saturation pixels (white plates of Яндекс, Документы, Play…) lose up to 26 % brightness,
     * colours keep theirs. Tinted: luminance mapped from a dark base to a light accent, like iOS tinted icons.
     */
    private fun restyle(tile: Bitmap, style: Int, tintColor: Int) {
        val w = tile.width
        val h = tile.height
        val px = IntArray(w * h)
        tile.getPixels(px, 0, w, 0, 0, w, h)
        val tr = Color.red(tintColor)
        val tg = Color.green(tintColor)
        val tb = Color.blue(tintColor)
        // Light end of the tinted ramp: the accent mixed a quarter towards white.
        val lr = tr + (255 - tr) / 4
        val lg = tg + (255 - tg) / 4
        val lb = tb + (255 - tb) / 4
        // A light plate is inverted, so every tinted icon ends up dark with a bright accent glyph.
        val invert = style == STYLE_TINTED && ringLuminance(px, w, h) > 140f
        for (i in px.indices) {
            val p = px[i]
            val a = p ushr 24
            if (a == 0) continue
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val lum = (299 * r + 587 * g + 114 * b) / 1000f
            px[i] = if (style == STYLE_SOFT) {
                val mx = max(r, max(g, b))
                val mn = min(r, min(g, b))
                var t = ((lum - 165f) / 90f).coerceIn(0f, 1f)
                t = t * t * (3 - 2 * t)
                val grey = (1f - (mx - mn) / 70f).coerceIn(0f, 1f)
                val f = 1f - 0.26f * t * grey
                (a shl 24) or ((r * f).toInt() shl 16) or ((g * f).toInt() shl 8) or (b * f).toInt()
            } else {
                val l = (lum / 255f).let { if (invert) 1f - it else it }.let { it * it * 0.35f + it * 0.65f }
                (a shl 24) or
                    ((TINT_DARK_R + (lr - TINT_DARK_R) * l).toInt() shl 16) or
                    ((TINT_DARK_G + (lg - TINT_DARK_G) * l).toInt() shl 8) or
                    (TINT_DARK_B + (lb - TINT_DARK_B) * l).toInt()
            }
        }
        tile.setPixels(px, 0, w, 0, 0, w, h)
    }

    /** Mean luminance of a ring at 1/8 of the size inside the edge (the icon's plate, past the squircle corners). */
    private fun ringLuminance(px: IntArray, w: Int, h: Int): Float {
        val m = w / 8
        var sum = 0f
        var n = 0
        fun take(x: Int, y: Int) {
            val p = px[y * w + x]
            sum += (299 * ((p shr 16) and 0xFF) + 587 * ((p shr 8) and 0xFF) + 114 * (p and 0xFF)) / 1000f
            n++
        }
        for (x in m until w - m) {
            take(x, m)
            take(x, h - 1 - m)
        }
        for (y in m until h - m) {
            take(m, y)
            take(w - 1 - m, y)
        }
        return if (n == 0) 0f else sum / n
    }

    /** Average colour of the opaque outer ring; used as the base behind round or transparent-edged icons. */
    private fun borderColor(px: IntArray, s: Int): Int {
        var r = 0
        var g = 0
        var b = 0
        var n = 0
        fun take(i: Int) {
            val p = px[i]
            if (Color.alpha(p) >= 200) {
                r += Color.red(p)
                g += Color.green(p)
                b += Color.blue(p)
                n++
            }
        }
        for (x in 0 until s) {
            take(x)
            take((s - 1) * s + x)
        }
        for (y in 1 until s - 1) {
            take(y * s)
            take(y * s + s - 1)
        }
        return if (n == 0) DEFAULT_BASE else Color.rgb(r / n, g / n, b / n)
    }

    companion object {
        const val STYLE_OFF = 0
        const val STYLE_SOFT = 1
        const val STYLE_TINTED = 2
        private const val FADE_MS = 180
        private const val TINT_DARK_R = 0x1A
        private const val TINT_DARK_G = 0x1C
        private const val TINT_DARK_B = 0x22
        private const val ALPHA_MIN = 24
        private const val FILL_RATIO = 0.72f
        private const val GLYPH_PLATE = 0x2EFFFFFF
        private val DEFAULT_BASE = Color.rgb(0x1E, 0x23, 0x28)
        private const val SHADOW = 0x40000000
    }
}
