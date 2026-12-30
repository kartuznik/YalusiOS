package ru.efim.padoslauncher

import android.annotation.SuppressLint
import android.os.SystemClock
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
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_library_category, parent, false)
        if (slop == 0) slop = ViewConfiguration.get(parent.context).scaledTouchSlop
        return Holder(view)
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
        holder.square.removeAllViews()
        if (squareReady(holder)) placeIcons(holder, tile)
        else holder.itemView.post { placeIcons(holder, tile) }
    }

    /** Icons wait until the square is measured and already shrunk to [maxSide]. */
    private fun squareReady(holder: Holder): Boolean {
        val side = minOf(holder.square.width, holder.square.height)
        if (side <= 0) return false
        return maxSide == Int.MAX_VALUE || side <= maxSide
    }

    private fun placeIcons(holder: Holder, tile: Tile) {
        val pos = holder.bindingAdapterPosition
        if (pos == RecyclerView.NO_POSITION || pos >= items.size || items[pos].category != tile.category) return
        if (!squareReady(holder)) {
            holder.square.post { placeIcons(holder, tile) }
            return
        }
        holder.square.removeAllViews()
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
            if (i < large.size) {
                val app = large[i]
                val view = ImageView(holder.square.context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = app.label
                }
                icons.load(app, view)
                holder.square.addView(view, FrameLayout.LayoutParams(icon, icon).apply {
                    leftMargin = left
                    topMargin = top
                })
                bindLaunch(view, view, app)
            } else if (split && i == 3) {
                val mini = miniBlock(holder.square, ordered.drop(3).take(4), icon)
                mini.setOnClickListener { onOpen(tile.category) }
                holder.square.addView(mini, FrameLayout.LayoutParams(icon, icon).apply {
                    leftMargin = left
                    topMargin = top
                })
            }
        }
    }

    private fun miniBlock(parent: View, apps: List<AppInfo>, side: Int): FrameLayout {
        val box = FrameLayout(parent.context)
        val gap = 4
        val mini = ((side - gap) / 2).coerceAtLeast(1)
        for (i in 0 until apps.size.coerceAtMost(4)) {
            val icon = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            icons.load(apps[i], icon)
            box.addView(icon, FrameLayout.LayoutParams(mini, mini).apply {
                leftMargin = (i % 2) * (mini + gap)
                topMargin = (i / 2) * (mini + gap)
            })
        }
        return box
    }

    private fun bindLaunch(cell: View, icon: ImageView, app: AppInfo) {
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
    }
}
