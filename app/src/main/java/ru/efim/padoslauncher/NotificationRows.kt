package ru.efim.padoslauncher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.max
import kotlin.math.min

/** Rows of the notification centre: a card (or the top of a collapsed stack) and the line above an open group. */
sealed class NotifyRow {
    abstract val pkg: String

    data class Header(override val pkg: String) : NotifyRow()

    /**
     * [group] is what a swipe removes: the whole stack for its top card, otherwise the card itself.
     * [index] is the card's place inside its group; [under] counts the other cards of an open group for its top one.
     */
    data class Card(val item: NotifyHub.Item, val group: List<NotifyHub.Item>, val index: Int, val under: Int = 0) : NotifyRow() {
        override val pkg: String get() = item.pkg

        /** Cards hidden under this one. */
        val more: Int get() = group.size - 1
    }

    /** Rows are matched by notification key; a stack stays the same row when a newer card takes its top. */
    class Diff(private val old: List<NotifyRow>, private val new: List<NotifyRow>) : DiffUtil.Callback() {
        override fun getOldListSize() = old.size
        override fun getNewListSize() = new.size
        override fun areItemsTheSame(o: Int, n: Int): Boolean {
            val a = old[o]
            val b = new[n]
            return when {
                a is Header && b is Header -> a.pkg == b.pkg
                a is Card && b is Card -> a.item.key == b.item.key || (a.more > 0 && b.more > 0 && a.pkg == b.pkg)
                else -> false
            }
        }
        override fun areContentsTheSame(o: Int, n: Int) = old[o] == new[n]
        /** Any payload: the holder is reused and only the changed card is rebound. */
        override fun getChangePayload(o: Int, n: Int): Any = Unit
    }
}

/**
 * Host of one card. Under the top of a collapsed stack it draws the edges of the cards below ([setStack]).
 * [GroupAnimator] moves the card's bottom edge and the stack edges without a layout pass; [GroupMotion] draws the
 * look of the stack over the card of an open group and dissolves it.
 */
class NotifyCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    private val density = resources.displayMetrics.density
    private val basePadding by lazy { (ROW_GAP * density).toInt() }
    val card: View by lazy { findViewById(R.id.nc_card) }
    private val more: TextView by lazy { findViewById(R.id.nc_more) }
    private var edges: Array<GlassDrawable>? = null
    private val dim = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    /** Edges the bound row shows: 0, 1 or 2. */
    var stack = 0
        private set

    /** How far the edges stick out now, 0…2; follows [stack] outside animations. */
    var shownStack = 0f
        private set

    /** The top card of the stack as [stackLook] measured it, and how much of it is seen, 0…1. */
    private var look: StackLook? = null
    private var lookAlpha = 0f

    private var ghost: CharSequence? = null
    private var ghostAt = 0f
    private var ghostX = 0f
    private var ghostAlpha = 0f
    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        // The card may hang past the row's own bounds while it is animated; the list still clips to its edges.
        clipChildren = false
    }

    val cardHeight: Int get() = card.height
    val cornerPx: Int get() = (CARD_RADIUS * density).toInt()

    /** The row as it is without «Ещё N» and the edges. */
    val plainRowHeight: Int
        get() = basePadding + card.measuredHeight -
            if (more.visibility == View.VISIBLE) (more.layoutParams as MarginLayoutParams).topMargin + more.height else 0

    /** Sizes of this card as the top of a stack: the card with «Ещё N», the whole row, the edges below the card. */
    class StackLook(
        val plainHeight: Int, val cardHeight: Int, val rowHeight: Int, val edges: Int, val count: Int, val baseline: Int,
    )

    /** How the card looks with [hidden] cards under it, whichever way it is laid out now. */
    fun stackLook(hidden: Int): StackLook {
        val gap = (more.layoutParams as MarginLayoutParams).topMargin
        var plain = card.measuredHeight
        if (more.visibility == View.VISIBLE) {
            plain -= gap + more.height
        } else {
            more.measure(
                MeasureSpec.makeMeasureSpec(card.width - card.paddingLeft - card.paddingRight, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
        }
        val height = plain + gap + more.measuredHeight
        val n = min(hidden, MAX_EDGES)
        val out = (n * EDGE_OUT * density).toInt()
        return StackLook(plain, height, height + basePadding + out, out, n, plain - card.paddingBottom + gap + more.baseline)
            .also { look = it }
    }

    /**
     * Shows the look of the stack over the card: 1 = exactly the stack, 0 = the card alone. Meanwhile the views are as
     * tall as the stack, without a layout pass: a drawable is not drawn past the bounds of its view.
     */
    fun dissolve(alpha: Float) {
        val l = look
        if (l != null && alpha > 0f) {
            card.bottom = card.top + l.cardHeight
            bottom = top + l.rowHeight
        }
        if (lookAlpha == alpha || l == null) return
        lookAlpha = alpha
        if (alpha <= 0f) {
            card.bottom = card.top + card.measuredHeight
            bottom = top + measuredHeight
        }
        (card.background as CardGlass).stack(alpha, l.plainHeight, more, card.paddingLeft, l.baseline)
        invalidate()
    }

    /** Baseline of «Ещё N» inside the row. */
    val moreBaseline: Float get() = (card.top + more.top + more.baseline).toFloat()

    fun setStack(count: Int) {
        val n = min(count, MAX_EDGES)
        stack = n
        shownStack = n.toFloat()
        setPadding(paddingLeft, paddingTop, paddingRight, basePadding + (n * EDGE_OUT * density).toInt())
        invalidate()
    }

    /** One frame of a move: the visible card height, the edges and «Ещё N», which fades in (or out as [oldMore]). */
    fun pose(cardH: Float, edgesOut: Float, moreAlpha: Float, oldMore: CharSequence?, oldMoreBaseline: Float, oldMoreAlpha: Float) {
        card.bottom = card.top + cardH.toInt()
        shownStack = edgesOut
        more.alpha = moreAlpha
        ghost = oldMore
        ghostAt = oldMoreBaseline
        ghostX = (card.left + card.paddingLeft).toFloat()
        ghostAlpha = oldMoreAlpha
        invalidate()
    }

    /** Back to what the layout says. */
    fun rest() {
        card.bottom = card.top + card.measuredHeight
        shownStack = stack.toFloat()
        more.alpha = 1f
        ghost = null
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        val l = look
        if (lookAlpha > 0f && l != null) {
            drawEdges(canvas, (card.top + l.cardHeight).toFloat(), l.count.toFloat(), lookAlpha)
        } else if (shownStack > 0f) {
            drawEdges(canvas, card.bottom.toFloat(), shownStack, 1f)
        }
        super.dispatchDraw(canvas)
        val text = ghost ?: return
        if (ghostAlpha <= 0f) return
        ghostPaint.set(more.paint)
        ghostPaint.color = more.currentTextColor
        ghostPaint.alpha = (ghostPaint.alpha * ghostAlpha).toInt()
        canvas.drawText(text, 0, text.length, ghostX, ghostAt, ghostPaint)
    }

    private fun drawEdges(canvas: Canvas, bottom: Float, shown: Float, alpha: Float) {
        val glass = edges ?: Array(MAX_EDGES) { GlassDrawable.light(context, CARD_RADIUS).also { it.callback = this } }.also { edges = it }
        val r = CARD_RADIUS * density
        val end = bottom + MAX_EDGES * EDGE_OUT * density + 1
        val saved = if (alpha < 1f) canvas.saveLayerAlpha(0f, bottom - r, width.toFloat(), end, (alpha * 255).toInt()) else canvas.save()
        canvas.clipRect(0f, bottom - r, width.toFloat(), end)
        for (k in MAX_EDGES downTo 1) {
            val out = min(shown, k.toFloat()) * EDGE_OUT * density
            if (shown <= k - 1) continue
            val inset = k * EDGE_INSET * density
            val g = glass[k - 1]
            g.setBounds(inset.toInt(), (card.top + out).toInt(), (width - inset).toInt(), (bottom + out).toInt())
            g.draw(canvas)
            dim.color = k * EDGE_DIM shl 24
            box.set(g.bounds)
            canvas.drawRoundRect(box, r, r, dim)
        }
        canvas.restoreToCount(saved)
    }

    override fun verifyDrawable(who: Drawable) = super.verifyDrawable(who) || edges?.any { it === who } == true

    companion object {
        const val CARD_RADIUS = 22f
        private const val ROW_GAP = 10f
        private const val MAX_EDGES = 2
        /** Each card below sticks out by this much and is narrower by the inset on both sides. */
        private const val EDGE_OUT = 7f
        private const val EDGE_INSET = 12.4f
        private const val EDGE_DIM = 0x16
    }
}

/**
 * Moves the rows of the notification centre in [DURATION_MS] when the notifications themselves change: rows fade and
 * shift to their new places. Opening and closing a group is [GroupMotion].
 *
 * Only translation, alpha and the card's bottom edge change per frame; there is no layout pass.
 * [leadOf] finds the top card of a group after the layout.
 */
class GroupAnimator(private val leadOf: (String) -> View?, private val onIdle: () -> Unit) : RecyclerView.ItemAnimator() {

    private enum class Fade { NONE, IN, OUT }

    private class Info : ItemHolderInfo() {
        var cardH = 0
        var stack = 0f
        var more: CharSequence? = null
        var moreBaseline = 0f
    }

    private class Motion(val holder: RecyclerView.ViewHolder) {
        val view: View = holder.itemView
        var fromY = 0f
        var toY = 0f
        var fade = Fade.NONE
        /** Set for a row that leaves together with its group's top card: the target is known after the layout. */
        var follow: String? = null
        var header: String? = null
        var before: Info? = null
        var toCardH = 0
        var toStack = 0
        var hasMore = false
    }

    private class Batch(val motions: MutableList<Motion>) {
        var anim: ValueAnimator? = null
    }

    private val pending = ArrayList<Motion>()
    private val batches = ArrayList<Batch>()
    private val clip = Rect()

    init {
        addDuration = DURATION_MS
        removeDuration = DURATION_MS
        moveDuration = DURATION_MS
        changeDuration = DURATION_MS
    }

    override fun canReuseUpdatedViewHolder(viewHolder: RecyclerView.ViewHolder) = true

    override fun canReuseUpdatedViewHolder(viewHolder: RecyclerView.ViewHolder, payloads: MutableList<Any>) = true

    override fun obtainHolderInfo(): ItemHolderInfo = Info()

    override fun recordPreLayoutInformation(
        state: RecyclerView.State, viewHolder: RecyclerView.ViewHolder, changeFlags: Int, payloads: MutableList<Any>,
    ) = super.recordPreLayoutInformation(state, viewHolder, changeFlags, payloads).also { note(it, viewHolder) }

    private fun note(info: ItemHolderInfo, holder: RecyclerView.ViewHolder) {
        val row = holder.itemView as? NotifyCardView ?: return
        val more = row.findViewById<TextView>(R.id.nc_more)
        (info as Info).apply {
            cardH = row.cardHeight
            stack = row.shownStack
            if (more.visibility == View.VISIBLE) {
                this.more = more.text
                moreBaseline = row.moreBaseline
            }
        }
    }

    override fun animateDisappearance(
        viewHolder: RecyclerView.ViewHolder, preLayoutInfo: ItemHolderInfo, postLayoutInfo: ItemHolderInfo?,
    ): Boolean {
        val row = (viewHolder as NotifyHolder).row
        when {
            // Pushed past the edge of the list by the cards above it.
            postLayoutInfo != null -> return move(viewHolder, preLayoutInfo, postLayoutInfo)
            // Swiped away: it is already off the screen.
            viewHolder.itemView.translationX != 0f || row == null -> {
                endAnimation(viewHolder)
                dispatchAnimationFinished(viewHolder)
                return false
            }
        }
        endAnimation(viewHolder)
        val m = Motion(viewHolder)
        if (row is NotifyRow.Header) {
            m.header = row.pkg
            m.follow = row.pkg
            m.fade = Fade.OUT
            m.view.translationZ = HEADER_Z
        } else {
            m.fade = Fade.OUT
            m.view.translationZ = -1f
        }
        return start(m)
    }

    override fun animateAppearance(
        viewHolder: RecyclerView.ViewHolder, preLayoutInfo: ItemHolderInfo?, postLayoutInfo: ItemHolderInfo,
    ): Boolean {
        if (preLayoutInfo != null) return move(viewHolder, preLayoutInfo, postLayoutInfo)
        endAnimation(viewHolder)
        val m = Motion(viewHolder)
        m.fade = Fade.IN
        return start(m)
    }

    override fun animatePersistence(
        viewHolder: RecyclerView.ViewHolder, preLayoutInfo: ItemHolderInfo, postLayoutInfo: ItemHolderInfo,
    ) = move(viewHolder, preLayoutInfo, postLayoutInfo)

    override fun animateChange(
        oldHolder: RecyclerView.ViewHolder, newHolder: RecyclerView.ViewHolder,
        preLayoutInfo: ItemHolderInfo, postLayoutInfo: ItemHolderInfo,
    ): Boolean {
        if (oldHolder !== newHolder) {
            endAnimation(oldHolder)
            dispatchAnimationFinished(oldHolder)
        }
        return move(newHolder, preLayoutInfo, postLayoutInfo)
    }

    private fun move(holder: RecyclerView.ViewHolder, pre: ItemHolderInfo, post: ItemHolderInfo): Boolean {
        val dy = pre.top + holder.itemView.translationY - post.top
        endAnimation(holder)
        val m = Motion(holder)
        m.fromY = dy
        val before = pre as Info
        val row = holder.itemView as? NotifyCardView
        if (row != null && before.cardH > 0) {
            val hasMore = row.findViewById<View>(R.id.nc_more).visibility == View.VISIBLE
            if (before.cardH != row.cardHeight || before.stack != row.stack.toFloat() || hasMore != (before.more != null)) {
                m.before = before
                m.toCardH = row.cardHeight
                m.toStack = row.stack
                m.hasMore = hasMore
            }
        }
        if (dy == 0f && m.before == null) {
            dispatchAnimationFinished(holder)
            return false
        }
        return start(m)
    }

    /** The first pose is set at once: this frame is drawn before [runPendingAnimations]. */
    private fun start(m: Motion): Boolean {
        pose(m, 0f)
        pending += m
        return true
    }

    override fun runPendingAnimations() {
        if (pending.isEmpty()) return
        val batch = Batch(ArrayList(pending))
        pending.clear()
        for (m in batch.motions) {
            val lead = m.follow?.let(leadOf) ?: continue
            m.toY = (lead.top - m.view.top).toFloat()
        }
        batches += batch
        batch.anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = DURATION_MS
            interpolator = EASE
            addUpdateListener { a -> frame(batch, a.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = finish(batch)
            })
            start()
        }
    }

    private fun frame(batch: Batch, f: Float) {
        for (m in batch.motions) pose(m, f)
        for (m in batch.motions) clipHeader(m)
    }

    private fun pose(m: Motion, f: Float) {
        m.view.translationY = m.fromY + (m.toY - m.fromY) * f
        m.view.alpha = when (m.fade) {
            Fade.NONE -> 1f
            Fade.IN -> f
            Fade.OUT -> 1f - f
        }
        val b = m.before ?: return
        (m.view as NotifyCardView).pose(
            cardH = b.cardH + (m.toCardH - b.cardH) * f,
            edgesOut = b.stack + (m.toStack - b.stack) * f,
            // «Ещё N» changes only at the ends of the move; a stack that stays a stack keeps it as is.
            moreAlpha = if (b.more == null && m.hasMore) max(0f, (f - 0.5f) * 2) else 1f,
            oldMore = b.more.takeIf { !m.hasMore },
            oldMoreBaseline = b.moreBaseline,
            oldMoreAlpha = max(0f, 1f - f * 2.5f),
        )
    }

    /** The group line shows only what the top card has already uncovered. */
    private fun clipHeader(m: Motion) {
        val lead = leadOf(m.header ?: return) ?: return
        val free = lead.top + lead.translationY - m.view.top - m.view.translationY
        clip.set(0, 0, m.view.width, free.toInt().coerceIn(0, m.view.height))
        m.view.clipBounds = clip
    }

    private fun reset(m: Motion) {
        m.view.translationY = 0f
        m.view.translationZ = 0f
        m.view.alpha = 1f
        m.view.clipBounds = null
        (m.view as? NotifyCardView)?.rest()
    }

    private fun finish(batch: Batch) {
        if (!batches.remove(batch)) return
        batch.motions.toList().forEach {
            reset(it)
            dispatchAnimationFinished(it.holder)
        }
        checkIdle()
    }

    override fun endAnimation(item: RecyclerView.ViewHolder) {
        pending.firstOrNull { it.holder === item }?.let {
            pending -= it
            reset(it)
            dispatchAnimationFinished(item)
        }
        for (batch in batches) {
            val m = batch.motions.firstOrNull { it.holder === item } ?: continue
            batch.motions -= m
            reset(m)
            dispatchAnimationFinished(item)
        }
    }

    override fun endAnimations() {
        val waiting = ArrayList(pending)
        pending.clear()
        waiting.forEach {
            reset(it)
            dispatchAnimationFinished(it.holder)
        }
        val running = ArrayList(batches)
        // Ending the animator runs finish(), which takes the batch out.
        running.forEach { it.anim?.end() }
        if (waiting.isNotEmpty() && running.isEmpty()) checkIdle()
    }

    override fun isRunning() = pending.isNotEmpty() || batches.isNotEmpty()

    private fun checkIdle() {
        if (isRunning) return
        dispatchAnimationsFinished()
        onIdle()
    }

    private companion object {
        const val DURATION_MS = 250L
        const val HEADER_Z = -100f
        /** Half of the way at half of the time; the soft start also hides the first, heavier frame. */
        val EASE = AccelerateDecelerateInterpolator()
    }
}

/** Holder of either row; [row] is what it shows now and stays readable while the row leaves. */
abstract class NotifyHolder(view: View) : RecyclerView.ViewHolder(view) {
    var row: NotifyRow? = null
}
