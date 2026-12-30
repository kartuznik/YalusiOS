package ru.efim.padoslauncher

import android.annotation.SuppressLint
import android.os.SystemClock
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

/**
 * Category tiles of «Все приложения». A large icon launches its app; a hold opens the menu and a further
 * move drags it out, the same gesture as the plain app grid. The mini block opens the category.
 */
class CategoryAdapter(
    private val icons: IconCache,
    private val onLaunch: (AppInfo, View) -> Unit,
    private val onMenu: (AppInfo, View) -> Unit,
    private val onDragOut: (AppInfo, View, Float, Float) -> Unit,
    private val onOpen: (AppCategory) -> Unit,
) : RecyclerView.Adapter<CategoryAdapter.Holder>() {

    class Tile(val category: AppCategory, val apps: List<AppInfo>)

    private var items: List<Tile> = emptyList()
    private var slop = 0
    var maxSide = Int.MAX_VALUE

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<Tile>) {
        items = list
        notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val square: FrameLayout = view.findViewById(R.id.category_square)
        val title: TextView = view.findViewById(R.id.category_title)
        val large = Array(4) {
            ImageView(view.context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        }
        val mini = FrameLayout(view.context)
        val miniIcons = Array(4) {
            ImageView(view.context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
        val menuSteps = arrayOfNulls<Runnable>(4)
        var iconLayout: View.OnLayoutChangeListener? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_library_category, parent, false)
        if (slop == 0) slop = ViewConfiguration.get(parent.context).scaledTouchSlop
        val holder = Holder(view)
        for (icon in holder.large) holder.square.addView(icon)
        for (icon in holder.miniIcons) holder.mini.addView(icon)
        holder.square.addView(holder.mini)
        return holder
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val tile = items[position]
        holder.title.text = holder.itemView.context.getString(tile.category.title)
        holder.title.setOnClickListener { onOpen(tile.category) }
        val square = holder.square as SquareFrame
        if (square.maxSide != maxSide) {
            square.maxSide = maxSide
            square.requestLayout()
        }
        clearIconWait(holder)
        if (squareReady(holder)) placeIcons(holder, tile)
        else {
            hideSlots(holder)
            waitForSquare(holder, tile)
        }
    }

    override fun onViewRecycled(holder: Holder) {
        clearIconWait(holder)
        hideSlots(holder)
    }

    /** Icons wait until the square is measured and already shrunk to [maxSide]. */
    private fun squareReady(holder: Holder): Boolean {
        val side = minOf(holder.square.width, holder.square.height)
        if (side <= 0) return false
        return maxSide == Int.MAX_VALUE || side <= maxSide
    }

    /** Places icons after the square is laid out and before this tile is drawn. */
    private fun waitForSquare(holder: Holder, tile: Tile) {
        if (holder.iconLayout != null) return
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!squareReady(holder)) return@OnLayoutChangeListener
            clearIconWait(holder)
            placeIcons(holder, tile)
        }
        holder.iconLayout = listener
        holder.square.addOnLayoutChangeListener(listener)
    }

    private fun clearIconWait(holder: Holder) {
        holder.iconLayout?.let(holder.square::removeOnLayoutChangeListener)
        holder.iconLayout = null
    }

    private fun hideSlots(holder: Holder) {
        holder.large.forEach { slot ->
            slot.visibility = View.GONE
            slot.setOnClickListener(null)
            slot.setOnTouchListener(null)
        }
        holder.mini.visibility = View.GONE
        holder.mini.setOnClickListener(null)
    }

    private fun placeIcons(holder: Holder, tile: Tile) {
        val pos = holder.bindingAdapterPosition
        if (pos == RecyclerView.NO_POSITION || pos >= items.size || items[pos].category != tile.category) return
        if (!squareReady(holder)) {
            waitForSquare(holder, tile)
            return
        }
        clearIconWait(holder)
        val inner = minOf(
            holder.square.width - holder.square.paddingLeft - holder.square.paddingRight,
            holder.square.height - holder.square.paddingTop - holder.square.paddingBottom,
        ).coerceAtLeast(1)
        val gap = (inner * 0.06f).toInt().coerceAtLeast(6)
        val icon = ((inner - gap) / 2).coerceAtLeast(1)
        val ordered = tile.apps
        val split = ordered.size > 4
        val large = if (split) ordered.take(3) else ordered
        for (i in 0 until 4) {
            val left = (i % 2) * (icon + gap)
            val top = (i / 2) * (icon + gap)
            val slot = holder.large[i]
            holder.menuSteps[i]?.let { slot.removeCallbacks(it) }
            holder.menuSteps[i] = null
            if (i < large.size) {
                val app = large[i]
                slot.visibility = View.VISIBLE
                slot.contentDescription = app.label
                icons.load(app, slot)
                slot.layoutParams = FrameLayout.LayoutParams(icon, icon).apply {
                    leftMargin = left
                    topMargin = top
                }
                holder.menuSteps[i] = bindLaunch(slot, slot, app)
            } else {
                slot.visibility = View.GONE
                slot.setImageDrawable(null)
                slot.contentDescription = null
                slot.setOnClickListener(null)
                slot.setOnTouchListener(null)
            }
        }
        if (split) {
            holder.mini.visibility = View.VISIBLE
            holder.mini.setOnClickListener { onOpen(tile.category) }
            holder.mini.layoutParams = FrameLayout.LayoutParams(icon, icon).apply {
                leftMargin = (3 % 2) * (icon + gap)
                topMargin = (3 / 2) * (icon + gap)
            }
            bindMini(holder, ordered.drop(3).take(4), icon)
        } else {
            holder.mini.visibility = View.GONE
            holder.mini.setOnClickListener(null)
            holder.miniIcons.forEach {
                it.visibility = View.GONE
                it.setImageDrawable(null)
            }
        }
    }

    private fun bindMini(holder: Holder, apps: List<AppInfo>, side: Int) {
        val gap = 4
        val mini = ((side - gap) / 2).coerceAtLeast(1)
        for (i in 0 until 4) {
            val slot = holder.miniIcons[i]
            if (i < apps.size) {
                slot.visibility = View.VISIBLE
                icons.load(apps[i], slot)
                slot.layoutParams = FrameLayout.LayoutParams(mini, mini).apply {
                    leftMargin = (i % 2) * (mini + gap)
                    topMargin = (i / 2) * (mini + gap)
                }
            } else {
                slot.visibility = View.GONE
                slot.setImageDrawable(null)
            }
        }
    }

    private fun bindLaunch(cell: View, icon: ImageView, app: AppInfo): Runnable {
        var downX = 0f
        var downY = 0f
        var phase = 0
        val menuStep = Runnable {
            phase = 1
            cell.parent?.requestDisallowInterceptTouchEvent(true)
            val now = SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            cell.onTouchEvent(cancel)
            cancel.recycle()
            Haptics.longPress(cell.context)
            onMenu(app, icon)
        }
        cell.setOnClickListener { if (phase == 0) onLaunch(app, icon) }
        cell.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    phase = 0
                    view.removeCallbacks(menuStep)
                    view.postDelayed(menuStep, TwoPhasePress.MENU_MS)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val moved = hypot(e.rawX - downX, e.rawY - downY) > slop
                    when {
                        phase == 2 -> true
                        !moved -> phase == 1
                        phase == 0 -> {
                            view.removeCallbacks(menuStep)
                            false
                        }
                        else -> {
                            phase = 2
                            view.removeCallbacks(menuStep)
                            onDragOut(app, icon, e.rawX, e.rawY)
                            true
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> phase != 0
                else -> {
                    view.removeCallbacks(menuStep)
                    val held = phase != 0
                    phase = 0
                    held
                }
            }
        }
        return menuStep
    }
}
