package ru.efim.padoslauncher

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * iPadOS context menu drawn inside the home window. A PopupWindow or Dialog is a separate focusable window:
 * it takes the focus from the activity and the system status bar comes back over ours.
 *
 * A full-screen scrim dims the screen by 40 % (no live blur: too costly on this tablet), except the status bar
 * and a rounded hole around the held icon, so the icon and its badge stay bright; a tap on it closes the menu.
 * Built on each [show] and removed on dismiss, so nothing stays in memory at rest.
 */
class GlassMenu(private val activity: Activity, private val root: FrameLayout, private val onClosed: () -> Unit) {

    /** A disabled item is shown dimmed and ignores taps (a full dock or home screen, instead of a toast). */
    class Item(
        val title: Int,
        val icon: Int,
        val destructive: Boolean = false,
        val enabled: Boolean = true,
        val action: () -> Unit,
    )

    private var scrim: Scrim? = null
    /** The scrim fading out after a dismiss; it still swallows taps until it is gone. */
    private var closing: Scrim? = null
    private val density = activity.resources.displayMetrics.density
    private val decelerate = DecelerateInterpolator()

    val isOpen: Boolean get() = scrim != null

    /**
     * [topInset] is our status bar height (left undimmed), [bottomInset] the navigation bar.
     * [center] centres the panel on the anchor (dock); otherwise it lines up with the anchor's left edge.
     * [side] puts it beside the anchor first (inside a folder, where above or below it would cover the
     * neighbouring icons); without it the side is the fallback when neither above nor below fits.
     */
    fun show(
        anchor: View,
        items: List<Item>,
        topInset: Int,
        bottomInset: Int,
        center: Boolean = false,
        side: Boolean = false,
    ) {
        dismiss(animate = false)
        closing?.let {
            // A new menu replaces the fading one: it goes at once, and only the new one reports its closing.
            closing = null
            it.animate().cancel()
            root.removeView(it)
        }
        val hole = anchorRect(anchor)
        val s = Scrim(activity, topInset.toFloat(), hole, 18 * density)
        s.setOnClickListener { dismiss() }

        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (6 * density).toInt()
            setPadding(0, pad, 0, pad)
            val radius = resources.getDimension(R.dimen.menu_radius) / density
            background = GlassDrawable.panel(activity, radius)
            GlassDrawable.clip(this, radius)
            isClickable = true
        }
        val inflater = LayoutInflater.from(activity)
        items.forEach { item ->
            if (panel.childCount > 0) inflater.inflate(R.layout.popup_divider, panel, true)
            val tv = inflater.inflate(R.layout.popup_item, panel, false) as TextView
            val color = activity.getColor(if (item.destructive) R.color.destructive else R.color.white)
            tv.setText(item.title)
            tv.setTextColor(color)
            tv.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, item.icon, 0)
            tv.compoundDrawableTintList = ColorStateList.valueOf(color)
            if (item.enabled) {
                tv.setOnClickListener {
                    dismiss()
                    item.action()
                }
            } else {
                tv.alpha = DISABLED_ALPHA
                tv.isEnabled = false
                tv.background = null
            }
            panel.addView(tv)
        }

        val width = activity.resources.getDimensionPixelSize(R.dimen.menu_width)
        val gap = activity.resources.getDimensionPixelSize(R.dimen.menu_offset)
        val margin = (12 * density).toInt()
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val h = panel.measuredHeight
        val rootW = root.width.toFloat()
        val minY = (topInset + margin).toFloat()
        val maxY = (root.height - bottomInset - margin - h).toFloat().coerceAtLeast(minY)
        val above = hole.top - gap - h >= minY
        val fitsBelow = hole.bottom + gap + h <= root.height - bottomInset - margin
        val fitsRight = hole.right + gap + width <= rootW - margin
        val fitsLeft = hole.left - gap - width >= margin
        val beside = fitsRight || fitsLeft
        val besideX = if (fitsRight) hole.right + gap else hole.left - gap - width
        val besideY = hole.top.coerceIn(minY, maxY)

        val x: Float
        val y: Float
        var onSide = false
        when {
            side && beside -> { x = besideX; y = besideY; onSide = true }
            above || fitsBelow -> {
                y = if (above) hole.top - gap - h else hole.bottom + gap
                val x0 = if (center) hole.centerX() - width / 2f else hole.left + 7 * density
                x = x0.coerceIn(margin.toFloat(), (rootW - margin - width).coerceAtLeast(margin.toFloat()))
            }
            beside -> { x = besideX; y = besideY; onSide = true }
            else -> {
                // Nothing fits cleanly: stay on the roomier side of the hole, never over the held icon.
                x = if (hole.centerX() < rootW / 2) {
                    (hole.right + gap).coerceAtMost(rootW - width)
                } else {
                    (hole.left - gap - width).coerceAtLeast(0f)
                }
                y = besideY
                onSide = true
            }
        }

        s.addView(panel, FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = x.toInt()
            topMargin = y.toInt()
        })
        root.addView(s, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        scrim = s

        s.alpha = 0f
        s.animate().alpha(1f).setDuration(ANIM_MS).setInterpolator(decelerate).start()
        if (onSide) {
            panel.pivotX = if (x >= hole.right) 0f else width.toFloat()
            panel.pivotY = (hole.centerY() - y).coerceIn(0f, h.toFloat())
        } else {
            panel.pivotX = (hole.centerX() - x).coerceIn(0f, width.toFloat())
            panel.pivotY = if (y < hole.top) h.toFloat() else 0f
        }
        panel.scaleX = 0.85f
        panel.scaleY = 0.85f
        panel.animate().scaleX(1f).scaleY(1f).setDuration(ANIM_MS).setInterpolator(decelerate).start()
    }

    fun dismiss(animate: Boolean = true) {
        val s = scrim ?: return
        scrim = null
        s.animate().cancel()
        if (!animate) {
            root.removeView(s)
            onClosed()
            return
        }
        s.closed = true
        closing = s
        s.animate().alpha(0f).setDuration(120).withEndAction {
            if (closing !== s) return@withEndAction
            closing = null
            root.removeView(s)
            onClosed()
        }.start()
    }

    /**
     * The anchor's unscaled bounds in [root]. The press spring may be halfway through scaling the anchor or
     * one of its parents (the icon box in a folder), so the window position is undone by the whole chain's scale.
     */
    private fun anchorRect(anchor: View): RectF {
        val a = IntArray(2).also(anchor::getLocationInWindow)
        val r = IntArray(2).also(root::getLocationInWindow)
        var scale = 1f
        var v: View? = anchor
        while (v != null && v !== root) {
            scale *= v.scaleX
            v = v.parent as? View
        }
        val cx = a[0] - r[0] + anchor.width * scale / 2f
        val cy = a[1] - r[1] + anchor.height * scale / 2f
        val pad = 7 * density
        return RectF(cx - anchor.width / 2f - pad, cy - anchor.height / 2f - pad, cx + anchor.width / 2f + pad, cy + anchor.height / 2f + pad)
    }

    @SuppressLint("ViewConstructor")
    private class Scrim(context: Context, private val top: Float, private val hole: RectF, private val radius: Float) :
        FrameLayout(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = DIM }
        private val path = Path()

        /** Fading out: every touch stops here, nothing reaches the items or the icons under the scrim. */
        var closed = false

        init {
            setWillNotDraw(false)
            isClickable = true
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            path.reset()
            path.addRect(0f, top, w.toFloat(), h.toFloat(), Path.Direction.CW)
            val cut = Path().apply { addRoundRect(hole, radius, radius, Path.Direction.CW) }
            path.op(cut, Path.Op.DIFFERENCE)
        }

        override fun onDraw(canvas: Canvas) = canvas.drawPath(path, paint)

        override fun onInterceptTouchEvent(ev: MotionEvent) = closed || super.onInterceptTouchEvent(ev)

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent) = closed || super.onTouchEvent(event)
    }

    private companion object {
        const val ANIM_MS = 160L
        const val DIM = 0x66000000
        const val DISABLED_ALPHA = 0.35f
    }
}
