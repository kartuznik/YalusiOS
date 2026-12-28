package ru.efim.padoslauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.widget.TextView

/**
 * Glass of a notification card. While its group opens or closes, the bounds are those of the stack: its taller glass
 * with «Ещё N» lies over the glass of the card and dissolves ([stack]), and neither changes its height on the way.
 */
class CardGlass(private val context: Context, private val radius: Float) : Drawable(), Drawable.Callback {

    private val card = GlassDrawable.light(context, radius).also { it.callback = this }
    private var stack: GlassDrawable? = null
    private var stackAlpha = 0f
    private var cardHeight = 0
    private var label: CharSequence = ""
    private var labelX = 0f
    private var labelY = 0f
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun stack(alpha: Float, cardHeight: Int, more: TextView, x: Int, baseline: Int) {
        stackAlpha = alpha
        this.cardHeight = cardHeight
        if (alpha > 0f) {
            if (stack == null) stack = GlassDrawable.light(context, radius).also { it.callback = this }
            label = more.text
            labelX = x.toFloat()
            labelY = baseline.toFloat()
            labelPaint.set(more.paint)
            labelPaint.color = more.currentTextColor
        }
        invalidateSelf()
    }

    /** Builds the gradients; for a card prepared ahead that happens before its first frame. */
    override fun onBoundsChange(bounds: Rect) {
        if (stackAlpha <= 0f) card.bounds = bounds
    }

    override fun draw(canvas: Canvas) {
        val glass = stack
        if (glass == null || stackAlpha <= 0f) {
            card.bounds = bounds
            card.draw(canvas)
            return
        }
        card.setBounds(bounds.left, bounds.top, bounds.right, bounds.top + cardHeight)
        glass.bounds = bounds
        // Over the wallpaper both are opaque and one simply covers the other; without it they swap.
        if (stackAlpha < 1f) faded(canvas, if (Backdrop.current == null) 1f - stackAlpha else 1f) { card.draw(canvas) }
        faded(canvas, stackAlpha) {
            glass.draw(canvas)
            canvas.drawText(label, 0, label.length, labelX, labelY, labelPaint)
        }
    }

    /** As one picture: fading each pass of the glass on its own needs other shaders, built on first use. */
    private inline fun faded(canvas: Canvas, alpha: Float, draw: () -> Unit) {
        if (alpha >= 1f) return draw()
        val b = bounds
        val layer = canvas.saveLayerAlpha(
            b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), (alpha * 255).toInt(),
        )
        draw()
        canvas.restoreToCount(layer)
    }

    override fun setAlpha(alpha: Int) {
        card.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        card.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    override fun invalidateDrawable(who: Drawable) = invalidateSelf()

    override fun scheduleDrawable(who: Drawable, what: Runnable, time: Long) = scheduleSelf(what, time)

    override fun unscheduleDrawable(who: Drawable, what: Runnable) = unscheduleSelf(what)
}
