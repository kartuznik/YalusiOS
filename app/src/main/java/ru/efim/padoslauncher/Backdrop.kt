package ru.efim.padoslauncher

import android.Manifest
import android.app.WallpaperManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewTreeObserver
import kotlin.math.max

/**
 * The blurred picture behind every glass surface: either the system wallpaper (decoded at 1/8, ~100 KB)
 * or the PadOS preset that replaces it on the home screen.
 *
 * [imageW]×[imageH] is the source size in screen pixels; it is shown the way ImageWallpaper does with
 * centred offsets: scaled to cover the screen and centred.
 */
class Backdrop(val bitmap: Bitmap, private val imageW: Int, private val imageH: Int) {

    fun matrixFor(screenX: Int, screenY: Int, out: Matrix) {
        val cover = max(1f, max(screenW / imageW.toFloat(), screenH / imageH.toFloat()))
        val left = (screenW - imageW * cover) / 2
        val top = (screenH - imageH * cover) / 2
        val s = imageW * cover / bitmap.width
        out.setScale(s, s)
        out.postTranslate(left - screenX, top - screenY)
    }

    companion object {
        private const val SAMPLE = 8
        private const val BLUR_RADIUS = 4

        /** Real display size for the current rotation; the activity sets it on every (re)creation. */
        var screenW = 1280
        var screenH = 800

        /** null = no wallpaper access (or a live wallpaper): glass falls back to its opaque tint. */
        @Volatile
        var current: Backdrop? = null

        /** Bumped whenever [current] changes; glass drawables rebuild their tint when it moves. */
        @Volatile
        var version = 0
            private set

        fun set(b: Backdrop?) {
            current = b
            version++
        }

        fun canReadWallpaper(context: Context) =
            context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

        /**
         * Decodes the system wallpaper at 1/[SAMPLE] and blurs it. Off the main thread.
         * [sample] > [SAMPLE] gives a sharper, smaller thumbnail for the settings gallery (no blur).
         */
        fun decodeSystem(context: Context, sample: Int = SAMPLE, blur: Boolean = true): Pair<Bitmap, IntArray>? {
            if (!canReadWallpaper(context)) return null
            val wm = WallpaperManager.getInstance(context)
            if (wm.wallpaperInfo != null) return null
            return try {
                wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)?.use { pfd ->
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                        inMutable = true
                    }
                    val bmp = BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor, null, opts) ?: return null
                    if (blur) boxBlur(bmp, BLUR_RADIUS)
                    // Sampling divides by a power of two, so the source size comes back exactly enough for mapping.
                    bmp to intArrayOf(bmp.width * sample, bmp.height * sample)
                }
            } catch (e: Exception) {
                null
            }
        }

        fun loadSystem(context: Context): Backdrop? =
            decodeSystem(context)?.let { (bmp, size) -> Backdrop(bmp, size[0], size[1]) }

        /** A preset rendered at 1/8 of the current screen; it is already soft, one light pass is enough. */
        fun forPreset(preset: WallPreset): Backdrop {
            val w = max(8, screenW / SAMPLE)
            val h = max(8, screenH / SAMPLE)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            WallPresetDrawable(preset).apply { setBounds(0, 0, w, h); draw(Canvas(bmp)) }
            boxBlur(bmp, 2)
            return Backdrop(bmp, screenW, screenH)
        }

        /** Three box passes ≈ gaussian. Edges clamp, so the borders don't darken. */
        private fun boxBlur(bmp: Bitmap, radius: Int) {
            val w = bmp.width
            val h = bmp.height
            val a = IntArray(w * h)
            val b = IntArray(w * h)
            bmp.getPixels(a, 0, w, 0, 0, w, h)
            repeat(3) {
                pass(a, b, w, h, radius, horizontal = true)
                pass(b, a, w, h, radius, horizontal = false)
            }
            bmp.setPixels(a, 0, w, 0, 0, w, h)
        }

        private fun pass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
            val lines = if (horizontal) h else w
            val len = if (horizontal) w else h
            val n = 2 * r + 1
            for (line in 0 until lines) {
                fun at(i: Int): Int {
                    val k = i.coerceIn(0, len - 1)
                    return if (horizontal) src[line * w + k] else src[k * w + line]
                }
                var sr = 0
                var sg = 0
                var sb = 0
                for (i in -r..r) {
                    val p = at(i)
                    sr += (p shr 16) and 0xFF
                    sg += (p shr 8) and 0xFF
                    sb += p and 0xFF
                }
                for (i in 0 until len) {
                    val o = if (horizontal) line * w + i else i * w + line
                    dst[o] = (0xFF shl 24) or ((sr / n) shl 16) or ((sg / n) shl 8) or (sb / n)
                    val add = at(i + r + 1)
                    val sub = at(i - r)
                    sr += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                    sg += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                    sb += (add and 0xFF) - (sub and 0xFF)
                }
            }
        }
    }
}

/**
 * Paints the [Backdrop] under one glass drawable, aligned to its host view's place on screen.
 * The host is watched before each frame: if it moved (slide-in, scroll, reorder) the drawable is redrawn,
 * otherwise the recorded display list would keep the old wallpaper fragment.
 */
class BackdropPainter(private val owner: Drawable) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()
    private val loc = IntArray(2)
    private var shaderOf: Bitmap? = null
    private var host: View? = null
    private var lastX = Int.MIN_VALUE
    private var lastY = Int.MIN_VALUE

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        // A hidden host never draws, so its last position never catches up: checking it would redraw forever.
        host?.takeIf { it.isShown }?.let { v ->
            v.getLocationOnScreen(loc)
            if (loc[0] != lastX || loc[1] != lastY) owner.invalidateSelf()
        }
        true
    }

    private val attach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = v.viewTreeObserver.addOnPreDrawListener(preDraw)
        override fun onViewDetachedFromWindow(v: View) = v.viewTreeObserver.removeOnPreDrawListener(preDraw)
    }

    /** Paint with the wallpaper shader for this frame, or null when there is nothing to show. */
    fun prepare(): Paint? {
        val bd = Backdrop.current ?: return null
        val view = hostView() ?: return null
        bind(view)
        if (shaderOf !== bd.bitmap) {
            paint.shader = BitmapShader(bd.bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            shaderOf = bd.bitmap
        }
        view.getLocationOnScreen(loc)
        lastX = loc[0]
        lastY = loc[1]
        bd.matrixFor(lastX, lastY, matrix)
        paint.shader.setLocalMatrix(matrix)
        return paint
    }

    fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    private fun hostView(): View? {
        var cb: Any? = owner.callback
        while (cb is Drawable) cb = cb.callback
        return cb as? View
    }

    private fun bind(view: View) {
        if (host === view) return
        host?.let {
            it.removeOnAttachStateChangeListener(attach)
            it.viewTreeObserver.removeOnPreDrawListener(preDraw)
        }
        host = view
        view.addOnAttachStateChangeListener(attach)
        if (view.isAttachedToWindow) view.viewTreeObserver.addOnPreDrawListener(preDraw)
    }

    /** Снимает слушатели, если стекло больше не рисуется на этом окне. */
    fun detach() {
        host?.let {
            it.removeOnAttachStateChangeListener(attach)
            it.viewTreeObserver.removeOnPreDrawListener(preDraw)
        }
        host = null
        lastX = Int.MIN_VALUE
        lastY = Int.MIN_VALUE
    }
}
