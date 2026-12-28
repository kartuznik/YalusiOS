package ru.efim.padoslauncher

import android.graphics.Rect
import android.view.Choreographer
import android.view.View
import android.view.animation.AnimationUtils
import android.view.animation.PathInterpolator
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Opens or closes one group of the notification centre. The rows are laid out once, as the open group; a single
 * number, 0 (stack) … 1 (open), then says where each of them is drawn, so the way back is the same way.
 *
 * The cards under the top one move as one block with their usual gaps and come out from under it, last card
 * first; the rows below move along. The top card keeps its text and icon in place while the lower strip of the
 * stack («Ещё N» and the edges) dissolves ([NotifyCardView.stackLook]). The group line is uncovered above it.
 *
 * Time runs from the first frame that is shown, and a late frame moves the rows by [MAX_STEP_MS] at most.
 */
class GroupMotion(
    private val list: MaxHeightRecyclerView,
    val pkg: String,
    /** Adapter position of the group line and how many cards of the group are laid out under it. */
    private val at: Int,
    private val cards: Int,
    /** Cards under the top one, for «Ещё N». */
    private val hidden: Int,
    opening: Boolean,
    /** Where the stack was on the screen; null when the group closes: then it depends on what is below. */
    private val stackTop: Int?,
    /** Scale of the pressed card, taken over from [PressSpring]. */
    pressed: Float,
    private val onEnd: (open: Boolean) -> Unit,
) {
    private class Part(val view: View, val role: Int, val card: View?)

    private val parts = ArrayList<Part>()
    private var lead: NotifyCardView? = null
    private var header: View? = null
    private var leadHeight = 0
    /** The group is taller than its stack by this much. */
    private var growth = 0
    private var edges = 0
    /** How much lower than its line the stack stands. */
    private var shift = 0
    private var placed = false

    /** 0 = stack, 1 = open. */
    private var at01 = if (opening) 0f else 1f
    private var from = at01
    private var to = 1f - at01
    private var elapsed = 0f
    private var length = DURATION_MS
    private var scaleFrom = pressed
    private var scaleTime = if (pressed == 1f) SCALE_DONE else 0f
    /** The one card that is coming back from a press; null = the whole group with its top card. */
    private var scaled: View? = null
    private var lastFrame = 0L
    private var done = false
    private val clip = Rect()

    /** The list is scrolled so that the closed stack stands here. */
    val closedTop: Int get() = (header?.top ?: 0) + shift

    private val tick = Choreographer.FrameCallback { step(it / 1_000_000) }

    /** After every layout pass while the group moves: finds the rows again and puts them in their places. */
    fun place() {
        if (done) return
        parts.clear()
        for (i in 0 until list.childCount) {
            val view = list.getChildAt(i)
            val pos = list.getChildViewHolder(view).layoutPosition
            val role = when {
                pos < at -> ABOVE
                pos == at -> HEADER
                pos == at + 1 -> LEAD
                pos <= at + cards -> BLOCK
                else -> BELOW
            }
            parts += Part(view, role, if (role == LEAD || role == BLOCK) (view as NotifyCardView).card else null)
        }
        val line = parts.firstOrNull { it.role == HEADER }?.view
        val top = parts.firstOrNull { it.role == LEAD }?.view as? NotifyCardView
        val last = parts.lastOrNull { it.role == LEAD || it.role == BLOCK }?.view
        if (line == null || top == null || last == null) {
            // A layout pass is running: the rows may change only after it.
            stop()
            list.post { onEnd(to == 1f) }
            return
        }
        header = line
        lead = top
        val stack = top.stackLook(hidden)
        leadHeight = stack.plainHeight
        edges = stack.edges
        growth = last.bottom - line.top - stack.rowHeight
        if (!placed) {
            shift = if (stackTop != null) stackTop - line.top else closingShift()
        }
        for (p in parts) p.view.translationZ = when (p.role) {
            BLOCK -> -1f - list.getChildViewHolder(p.view).layoutPosition + at
            HEADER -> HEADER_Z
            else -> 0f
        }
        if (!placed) {
            placed = true
            lastFrame = AnimationUtils.currentAnimationTimeMillis()
            // This very frame already shows the first step.
            advance(FIRST_STEP_MS)
            Choreographer.getInstance().postFrameCallback(tick)
        }
        pose()
    }

    /** Closing leaves less to show; at the end of the list everything comes down to fill it. */
    private fun closingShift(): Int {
        val first = list.getChildAt(0)
        val bottom = list.getChildAt(list.childCount - 1)
        val end = bottom.bottom - growth
        if (list.getChildViewHolder(bottom).layoutPosition < (list.adapter?.itemCount ?: 0) - 1) return 0
        val whole = list.getChildViewHolder(first).layoutPosition == 0
        val room = if (whole) min(list.maxHeightPx, end - first.top) else list.maxHeightPx
        return (room - end).coerceIn(0, max(0, -first.top))
    }

    /** Turns back from where the rows are now. [card] is the one that was tapped, if it was a card. */
    fun reverse(card: View? = null) {
        if (done) return
        from = at01
        to = 1f - to
        elapsed = 0f
        length = max(MIN_DURATION_MS, DURATION_MS * abs(to - from))
        if (card != null) {
            for (p in parts) if (p.card != null && p.card !== card && scaleTime < SCALE_DONE) setScale(p.card, 1f)
            card.animate().cancel()
            scaled = card
            scaleFrom = card.scaleX
            scaleTime = 0f
        }
    }

    private fun step(now: Long) {
        if (done || !list.isAttachedToWindow) return
        val dt = (now - lastFrame).coerceIn(0, MAX_STEP_MS)
        lastFrame = now
        advance(dt.toFloat())
        if (elapsed >= length) {
            stop()
            onEnd(to == 1f)
            return
        }
        pose()
        Choreographer.getInstance().postFrameCallback(tick)
    }

    private fun advance(ms: Float) {
        elapsed += ms
        scaleTime += ms
        at01 = from + (to - from) * EASE.getInterpolation(min(1f, elapsed / length))
    }

    private fun pose() {
        val top = lead ?: return
        val line = header ?: return
        val back = 1f - at01
        val rest = shift * back
        val leadY = (rest - (top.top - line.top) * back).roundToInt()
        val blockY = (rest - (growth + edges) * back).roundToInt()
        val belowY = (rest - growth * back).roundToInt()
        val restY = rest.roundToInt()
        val dissolve = ((DISSOLVE_END - at01) / (DISSOLVE_END - DISSOLVE_START)).coerceIn(0f, 1f)
        val glass = Backdrop.current != null
        // Under the top card there is nothing to draw; its rounded corners still show the card below.
        val cut = top.top + leadY + leadHeight - if (glass) top.cornerPx else 0
        val scaling = scaleTime < SCALE_DONE
        val scale = scaleFrom + (1f - scaleFrom) * EASE.getInterpolation(min(1f, scaleTime / SCALE_MS))
        for (p in parts) {
            val v = p.view
            when (p.role) {
                ABOVE -> v.translationY = restY.toFloat()
                BELOW -> v.translationY = belowY.toFloat()
                LEAD -> v.translationY = leadY.toFloat()
                HEADER -> {
                    v.translationY = restY.toFloat()
                    clip.set(0, 0, v.width, (top.top + leadY - v.top - restY).coerceIn(0, v.height))
                    v.clipBounds = clip
                }
                BLOCK -> {
                    v.translationY = blockY.toFloat()
                    clip.set(0, (cut - v.top - blockY).coerceIn(0, v.height), v.width, v.height)
                    v.clipBounds = if (clip.top == 0) null else clip
                    // Without the wallpaper the top card is see-through, so what is under it only fades in.
                    v.alpha = if (glass) 1f else 1f - dissolve
                }
            }
            if (scaling && p.card != null && (scaled == null || scaled === p.card)) setScale(p.card, scale)
        }
        top.dissolve(dissolve)
    }

    /** Leaves every row as the layout has it. */
    fun stop() {
        if (done) return
        done = true
        Choreographer.getInstance().removeFrameCallback(tick)
        for (p in parts) reset(p.view)
        parts.clear()
    }

    companion object {
        private const val ABOVE = 0
        private const val HEADER = 1
        private const val LEAD = 2
        private const val BLOCK = 3
        private const val BELOW = 4
        private const val DURATION_MS = 250f
        private const val MIN_DURATION_MS = 120f
        private const val FIRST_STEP_MS = 16f
        private const val MAX_STEP_MS = 25L
        private const val SCALE_MS = 130f
        private const val SCALE_DONE = SCALE_MS + MAX_STEP_MS
        private const val HEADER_Z = -100f
        /** Between these points of the way the strip with «Ещё N» dissolves; near the stack it is whole. */
        private const val DISSOLVE_START = 0.12f
        private const val DISSOLVE_END = 0.45f
        /** Starts at once, slows down at the end; at most 12 % of the way in one frame. */
        private val EASE = PathInterpolator(0.33f, 0.5f, 0.4f, 1f)

        fun reset(row: View) {
            row.translationY = 0f
            row.translationZ = 0f
            row.alpha = 1f
            row.clipBounds = null
            (row as? NotifyCardView)?.run {
                dissolve(0f)
                setScale(card, 1f)
            }
        }

        private fun setScale(v: View, scale: Float) {
            v.scaleX = scale
            v.scaleY = scale
        }
    }
}
