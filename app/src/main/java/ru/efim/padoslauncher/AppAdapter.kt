package ru.efim.padoslauncher

import android.annotation.SuppressLint
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.hypot

/**
 * App cells of «Все приложения» and search. A still hold of [TwoPhasePress.MENU_MS] opens the context menu;
 * a move past the touch slop before that scrolls the list as usual. Once the menu is up, a move past the slop
 * closes it and hands the app to [onDragOut]: the copy is lifted and the drag goes on over home and dock.
 */
class AppAdapter(
    private val icons: IconCache,
    private val onClick: (AppInfo, View) -> Unit,
    private val onLongClick: (AppInfo, View) -> Unit,
    private val onDragOut: ((AppInfo, View, Float, Float) -> Unit)? = null,
    /** Vertical padding of each cell in px; negative keeps the layout default. */
    private val verticalPad: Int = -1,
) : RecyclerView.Adapter<AppAdapter.Holder>() {

    private var items: List<AppInfo> = emptyList()

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<AppInfo>) {
        items = list
        notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.icon)
        val label: TextView = view.findViewById(R.id.label)
        var app: AppInfo? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
        if (verticalPad >= 0) view.setPadding(view.paddingLeft, verticalPad, view.paddingRight, verticalPad)
        val holder = Holder(view)
        view.setOnClickListener { holder.app?.let { onClick(it, holder.icon) } }
        attachGesture(holder)
        return holder
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val app = items[position]
        holder.app = app
        holder.label.text = app.label
        holder.icon.contentDescription = app.label
        icons.load(app, holder.icon)
    }

    private fun attachGesture(h: Holder) {
        val view = h.itemView
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var phase = IDLE
        val menuStep = Runnable {
            val app = h.app ?: return@Runnable
            phase = MENU
            // The list must not scroll away from under the open menu.
            view.parent?.requestDisallowInterceptTouchEvent(true)
            cancelTap(view)
            Haptics.longPress(view.context)
            PressSpring.release(h.icon)
            onLongClick(app, h.icon)
        }
        PressSpring.attach(view, h.icon, onTouch = { e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    phase = IDLE
                    view.removeCallbacks(menuStep)
                    view.postDelayed(menuStep, TwoPhasePress.MENU_MS)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val moved = hypot(e.rawX - downX, e.rawY - downY) > slop
                    when {
                        phase == DRAG -> true
                        !moved -> phase == MENU
                        phase == IDLE -> {
                            view.removeCallbacks(menuStep)
                            false
                        }
                        else -> {
                            phase = DRAG
                            val app = h.app
                            if (app != null) onDragOut?.invoke(app, h.icon, e.rawX, e.rawY)
                            true
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> phase != IDLE
                else -> {
                    view.removeCallbacks(menuStep)
                    val was = phase
                    phase = IDLE
                    // With the menu or a drag under way the lift must not launch the app.
                    was != IDLE
                }
            }
        })
    }

    /** Ends the view's own pressed / tap tracking, so lifting the finger after the menu opened launches nothing. */
    private fun cancelTap(v: View) {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        v.onTouchEvent(cancel)
        cancel.recycle()
    }

    private companion object {
        const val IDLE = 0
        const val MENU = 1
        const val DRAG = 2
    }
}
