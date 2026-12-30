package ru.efim.padoslauncher

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Home grid: apps and glass folders; in edit mode cells wiggle, show «−» and start drags on move.
 * [topPad] leaves room above the icon for the badge and «−» overhang.
 */
class HomeAdapter(
    private val icons: IconCache,
    private val resolve: (String) -> AppInfo?,
    private val callbacks: Callbacks,
    private var topPad: Int,
    private var bottomPad: Int,
) : RecyclerView.Adapter<HomeAdapter.Holder>() {

    fun setVerticalPadding(top: Int, bottom: Int): Boolean {
        if (topPad == top && bottomPad == bottom) return false
        topPad = top
        bottomPad = bottom
        return true
    }

    interface Callbacks {
        fun onAppClick(info: AppInfo, from: View)
        fun onFolderClick(folder: HomeItem.Folder, from: View)

        /** Phase 1 of the long press: the context menu. */
        fun onItemLongPress(item: HomeItem, anchor: View)
        fun onRemove(item: HomeItem)
        fun onStartDrag(holder: Holder)

        /** Phase 2 held still: the menu goes and edit mode comes on in the same frame. */
        fun onLongPressEdit(holder: Holder)

        /** Phase 2 by moving: like [onLongPressEdit], and the cell is dragged right away. */
        fun onLongPressDrag(holder: Holder)
    }

    val items: MutableList<HomeItem> = ArrayList()

    /** Rebinds with a payload so holders survive the switch; a drag started in the same gesture keeps going. */
    var editMode = false
        set(value) {
            if (field == value) return
            field = value
            notifyItemRangeChanged(0, items.size, PAYLOAD_EDIT)
        }

    /**
     * Notification counts per package; a folder shows the sum of its apps. Bound straight onto the attached
     * cells: a change notification would let the item animator cancel the fly-in and leave icons transparent.
     */
    var badges: Map<String, Int> = emptyMap()
        set(value) {
            if (field == value) return
            field = value
            val rv = recycler ?: return
            for (i in 0 until rv.childCount) bindBadge(rv.getChildViewHolder(rv.getChildAt(i)) as Holder)
        }

    /**
     * Edit mode from a long press: «−» on and counts off on the attached cells in this very frame;
     * the payload rebind of [editMode] only adds the wiggle on the next one.
     */
    fun showEditNow() {
        val rv = recycler ?: return
        for (i in 0 until rv.childCount) {
            val h = rv.getChildViewHolder(rv.getChildAt(i)) as Holder
            h.badge.visibility = View.VISIBLE
            h.count.visibility = View.GONE
        }
    }

    private var recycler: RecyclerView? = null
    /** Покачивание режима правки. Снимается, пока главный экран не на переднем плане. */
    private var wiggling = true

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        recycler = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        recycler = null
    }

    var showLabels = true
        @SuppressLint("NotifyDataSetChanged")
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<HomeItem>) {
        items.clear()
        items.addAll(list)
        gapAt = -1
        notifyDataSetChanged()
    }

    fun move(from: Int, to: Int) {
        items.add(to, items.removeAt(from))
        notifyItemMoved(from, to)
    }

    fun removeAt(index: Int) {
        items.removeAt(index)
        notifyItemRemoved(index)
    }

    /**
     * An empty cell at this adapter position while an icon from the dock hovers over the grid, so the cells
     * after it make room; -1 when there is none. It is never part of [items] and never saved.
     */
    var gapAt = -1
        private set

    fun showGap(index: Int) {
        val at = index.coerceIn(0, items.size)
        when {
            gapAt == at -> Unit
            gapAt < 0 -> {
                gapAt = at
                notifyItemInserted(at)
            }
            else -> {
                val old = gapAt
                gapAt = at
                notifyItemMoved(old, at)
            }
        }
    }

    fun clearGap() {
        if (gapAt < 0) return
        val at = gapAt
        gapAt = -1
        notifyItemRemoved(at)
    }

    /** The dropped app takes the gap's cell (or the end of the grid when there is no gap). */
    fun fillGap(item: HomeItem) {
        val at = gapAt
        if (at < 0) {
            items.add(item)
            notifyItemInserted(items.size - 1)
            return
        }
        items.add(at, item)
        gapAt = -1
        notifyItemChanged(at)
    }

    private fun itemAt(position: Int): HomeItem? = when {
        gapAt < 0 || position < gapAt -> items.getOrNull(position)
        position == gapAt -> null
        else -> items.getOrNull(position - 1)
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val iconBox: FrameLayout = view.findViewById(R.id.icon_box)
        val icon: ImageView = view.findViewById(R.id.icon)
        val folderBox: FrameLayout = view.findViewById(R.id.folder_box)
        val badge: ImageView = view.findViewById(R.id.badge)
        val label: TextView = view.findViewById(R.id.label)
        val count: TextView = view.findViewById(R.id.notif_badge)
        val minis = ArrayList<ImageView>(4)
        var item: HomeItem? = null
        var wiggle: ObjectAnimator? = null
    }

    /** Folder preview geometry: the glass squircle's inner square and the mini icon size inside it. */
    private var inset = 0f
    private var inner = 0f
    private var mini = 0
    private var gap = 0f

    override fun getItemCount() = items.size + if (gapAt >= 0) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_home, parent, false)
        view.setPadding(view.paddingLeft, topPad, view.paddingRight, bottomPad)
        val h = Holder(view)
        val res = view.resources
        if (res.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) {
            val tile = res.getDimensionPixelSize(R.dimen.home_icon_tile)
            h.iconBox.layoutParams = h.iconBox.layoutParams.apply {
                width = tile
                height = tile
            }
        }
        buildFolderPreview(h)

        view.setOnClickListener {
            when (val item = h.item) {
                is HomeItem.App -> if (!editMode) resolve(item.pkg)?.let { callbacks.onAppClick(it, h.iconBox) }
                is HomeItem.Folder -> callbacks.onFolderClick(item, h.iconBox)
                null -> Unit
            }
        }
        h.badge.setOnClickListener { h.item?.let(callbacks::onRemove) }

        val slop = ViewConfiguration.get(parent.context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var dragging = false
        val press = TwoPhasePress(
            view,
            onMenu = {
                PressSpring.release(h.iconBox)
                h.item?.let { callbacks.onItemLongPress(it, h.iconBox) }
            },
            onEdit = { moved ->
                if (moved) {
                    dragging = true
                    callbacks.onLongPressDrag(h)
                } else {
                    callbacks.onLongPressEdit(h)
                }
            },
        )
        // In edit mode a short still hold picks the cell up (a move picks it up at once).
        val editHold = Runnable {
            if (editMode && !dragging) {
                dragging = true
                Haptics.longPress(view.context)
                callbacks.onStartDrag(h)
            }
        }
        PressSpring.attach(view, h.iconBox, onTouch = { e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    dragging = false
                    view.removeCallbacks(editHold)
                    if (editMode) view.postDelayed(editHold, EDIT_PICKUP_MS) else press.down(e)
                    false
                }
                MotionEvent.ACTION_MOVE -> when {
                    dragging -> true
                    hypot(e.rawX - downX, e.rawY - downY) <= slop -> press.handle(e)
                    editMode -> {
                        view.removeCallbacks(editHold)
                        dragging = true
                        callbacks.onStartDrag(h)
                        true
                    }
                    else -> press.handle(e)
                }
                MotionEvent.ACTION_CANCEL -> dragging || press.phase != TwoPhasePress.IDLE
                else -> {
                    view.removeCallbacks(editHold)
                    press.handle(e) || dragging
                }
            }
        })
        return h
    }

    /** Glass squircle inset like the icon bitmaps (their shadow margin); minis are placed per bind. */
    private fun buildFolderPreview(h: Holder) {
        val res = h.itemView.resources
        val tileDimen = if (res.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) {
            R.dimen.home_icon_tile
        } else {
            R.dimen.icon_tile
        }
        val tile = res.getDimensionPixelSize(tileDimen).toFloat()
        val shadow = res.getDimension(R.dimen.icon_shadow)
        val bitmap = res.getDimension(R.dimen.icon_bitmap) + 2 * shadow
        inset = tile * shadow / bitmap
        inner = tile - 2 * inset
        mini = (inner * 0.31f).roundToInt()
        gap = inner * 0.06f
        h.folderBox.background = InsetDrawable(SquircleGlassDrawable(), inset.roundToInt())
        // An InsetDrawable background turns its inset into view padding, which would shift every mini by it.
        h.folderBox.setPadding(0, 0, 0, 0)
        for (i in 0 until 4) {
            val iv = ImageView(h.itemView.context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            h.folderBox.addView(iv, FrameLayout.LayoutParams(mini, mini).apply { gravity = Gravity.START or Gravity.TOP })
            h.minis += iv
        }
    }

    /** 1 app sits in the centre, 2 form a centred row, 3–4 a centred 2×2 grid. */
    private fun layoutMinis(h: Holder, count: Int) {
        val pair = 2 * mini + gap
        val x0 = inset + (inner - (if (count == 1) mini.toFloat() else pair)) / 2
        val y0 = inset + (inner - (if (count <= 2) mini.toFloat() else pair)) / 2
        h.minis.forEachIndexed { i, iv ->
            val lp = iv.layoutParams as FrameLayout.LayoutParams
            lp.marginStart = (x0 + (i % 2) * (mini + gap)).roundToInt()
            lp.topMargin = (y0 + (i / 2) * (mini + gap)).roundToInt()
            iv.layoutParams = lp
        }
    }

    override fun onBindViewHolder(h: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_EDIT }) {
            if (h.item != null) bindEdit(h, position)
        } else {
            onBindViewHolder(h, position)
        }
    }

    private fun bindBadge(h: Holder) {
        val count = when (val item = h.item) {
            is HomeItem.App -> badges[item.pkg] ?: 0
            is HomeItem.Folder -> item.apps.sumOf { badges[it] ?: 0 }
            null -> 0
        }
        Badges.bind(h.count, count, hidden = editMode)
    }

    override fun onBindViewHolder(h: Holder, position: Int) {
        val item = itemAt(position)
        h.item = item
        if (item == null) {
            stopWiggle(h)
            h.itemView.visibility = View.INVISIBLE
            return
        }
        h.itemView.visibility = View.VISIBLE
        when (item) {
            is HomeItem.App -> {
                val info = resolve(item.pkg)
                h.folderBox.visibility = View.GONE
                h.icon.visibility = View.VISIBLE
                if (info != null) icons.load(info, h.icon) else h.icon.setImageDrawable(null)
                h.label.text = info?.label.orEmpty()
                h.iconBox.contentDescription = info?.label
            }
            is HomeItem.Folder -> {
                h.icon.visibility = View.GONE
                h.icon.setImageDrawable(null)
                h.folderBox.visibility = View.VISIBLE
                val shown = item.apps.take(4).mapNotNull(resolve)
                layoutMinis(h, shown.size)
                h.minis.forEachIndexed { i, iv ->
                    val info = shown.getOrNull(i)
                    if (info != null) {
                        iv.visibility = View.VISIBLE
                        icons.load(info, iv)
                    } else {
                        iv.visibility = View.GONE
                        iv.setImageDrawable(null)
                    }
                }
                h.label.text = item.title
                h.iconBox.contentDescription = item.title
            }
        }
        h.label.visibility = if (showLabels) View.VISIBLE else View.GONE
        bindEdit(h, position)
    }

    private fun bindEdit(h: Holder, position: Int) {
        h.badge.visibility = if (editMode) View.VISIBLE else View.GONE
        bindBadge(h)
        if (editMode && wiggling) startWiggle(h, position) else stopWiggle(h)
    }

    fun pauseWiggle() {
        wiggling = false
        val rv = recycler ?: return
        for (i in 0 until rv.childCount) {
            (rv.getChildViewHolder(rv.getChildAt(i)) as? Holder)?.let(::stopWiggle)
        }
    }

    fun resumeWiggle() {
        wiggling = true
        if (!editMode) return
        val rv = recycler ?: return
        for (i in 0 until rv.childCount) {
            val h = rv.getChildViewHolder(rv.getChildAt(i)) as? Holder ?: continue
            startWiggle(h, h.bindingAdapterPosition.coerceAtLeast(0))
        }
    }

    override fun onViewRecycled(h: Holder) {
        stopWiggle(h)
        h.itemView.alpha = 1f
    }

    private fun startWiggle(h: Holder, position: Int) {
        if (h.wiggle != null) return
        h.wiggle = ObjectAnimator.ofFloat(h.iconBox, View.ROTATION, -WIGGLE_DEG, WIGGLE_DEG).apply {
            duration = 118L + (position % 3) * 14L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            startDelay = (position % 4) * 30L
            start()
        }
    }

    private fun stopWiggle(h: Holder) {
        h.wiggle?.cancel()
        h.wiggle = null
        h.iconBox.rotation = 0f
    }

    companion object {
        const val WIGGLE_DEG = 1.4f
        /** Still hold that picks an icon up in edit mode (grid and dock). */
        const val EDIT_PICKUP_MS = 160L
        private const val PAYLOAD_EDIT = "edit"
    }
}
