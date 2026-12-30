package ru.efim.padoslauncher

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ScrollView
import android.widget.TextView

/** What the compact PadOS sheets change on the home screen; implemented by [MainActivity]. */
interface SheetHost {
    fun onLabelsChanged(show: Boolean)
    fun onRecentsChanged(show: Boolean)
    fun onBadgesChanged(show: Boolean)
    fun onEditHome()
    fun onGlassChanged(level: Int)
    fun onAccentChanged(index: Int)
    fun onClockStyleChanged(style: Int)
    fun onIconStyleChanged(style: Int)
    fun onGreetingChanged()
    fun onWarmToneChanged(on: Boolean)
    fun onWallpaperChanged(id: String)
    fun onHiddenChanged()
    fun onResetLayout()
    fun openSheet(kind: String)
}

/**
 * A compact glass window over a dimmed home screen: «Готово» or a tap outside closes it.
 * The layout provides `sheet_panel`, `sheet_scroll` and `sheet_done`; the view is inflated
 * for each open and [onClosed] drops it, so rows and icons don't stay in memory.
 */
abstract class GlassSheet(
    protected val activity: Activity,
    protected val root: View,
    private val onClosed: () -> Unit,
) {
    protected val panel: View = root.findViewById(R.id.sheet_panel)
    private val scroll: ScrollView = root.findViewById(R.id.sheet_scroll)
    protected val density = activity.resources.displayMetrics.density
    private val done: TextView = root.findViewById(R.id.sheet_done)
    private val decelerate = DecelerateInterpolator()

    val isOpen: Boolean get() = root.visibility == View.VISIBLE
    val scrollY: Int get() = scroll.scrollY

    init {
        panel.background = GlassDrawable.panel(activity, RADIUS)
        GlassDrawable.clip(panel, RADIUS)
        root.setOnClickListener { close() }
        Accent.links(done)
        done.setOnClickListener { close() }
    }

    /** Accent animation frame: relink «Готово» and redraw (switches read the accent on draw). */
    open fun refreshAccent() {
        Accent.links(done)
        invalidateTree(root)
    }

    private fun invalidateTree(v: View) {
        v.invalidate()
        if (v is ViewGroup) for (i in 0 until v.childCount) invalidateTree(v.getChildAt(i))
    }

    /** Fills the rows from the current prefs; called right before the sheet is shown. */
    protected abstract fun bind()

    /** Last chance to save edits (e.g. a text field) before the view goes away. */
    protected open fun onClosing() {}

    fun open(animate: Boolean = true, scrollTo: Int = 0) {
        bind()
        if (scrollTo > 0) scroll.post { scroll.scrollTo(0, scrollTo) }
        root.animate().cancel()
        root.visibility = View.VISIBLE
        if (!animate) {
            root.alpha = 1f
            return
        }
        root.alpha = 0f
        panel.translationY = activity.resources.getDimension(R.dimen.overlay_slide)
        root.animate().alpha(1f).setDuration(180).setInterpolator(decelerate).start()
        panel.animate().translationY(0f).setDuration(220).setInterpolator(decelerate).start()
    }

    fun close(animate: Boolean = true) {
        if (!isOpen) return
        onClosing()
        root.animate().cancel()
        if (!animate) {
            root.visibility = View.GONE
            onClosed()
            return
        }
        root.animate().alpha(0f).setDuration(150).withEndAction {
            root.visibility = View.GONE
            onClosed()
        }.start()
    }

    protected fun showSegs(list: List<TextView>, selected: Int) = list.forEachIndexed { i, tv ->
        val on = i == selected
        tv.setBackgroundResource(if (on) R.drawable.seg_selected else 0)
        tv.setTextColor(activity.getColor(if (on) R.color.white else R.color.chip_dim))
    }

    protected fun dp(v: Float) = (v * density).toInt()

    companion object {
        const val RADIUS = 34f

        const val SETTINGS = "settings"
        const val APPEARANCE = "appearance"
        const val CLOCK = "clock"
        const val HIDDEN = "hidden"
        const val LOCK_LEFT = "lock_left"
        const val LOCK_RIGHT = "lock_right"
        const val STANDBY = "standby"
    }
}
