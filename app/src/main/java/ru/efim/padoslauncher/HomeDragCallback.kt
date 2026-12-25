package ru.efim.padoslauncher

import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/**
 * Drag in home edit mode. ItemTouchHelper's own overlap-based swapping would always reorder before the
 * finger reaches an icon's centre, so swaps and merges are driven by dwell timers instead:
 * resting over the edge of a cell swaps, resting over its centre grows a glass halo behind the target and,
 * once the dwell completes, dropping makes a folder (or adds to the folder under the finger).
 *
 * The dragged icon is the floating copy of [layer]. Over the dock the grid timers pause and [dockZone]
 * takes over: releasing there flies the copy into the dock's open slot and the cell leaves the grid.
 */
class HomeDragCallback(
    private val adapter: HomeAdapter,
    private val overlay: FrameLayout,
    private val layer: DragLayer,
    private val dockZone: DockZone,
    private val onMerge: (from: Int, to: Int) -> Unit,
    private val onDragChanged: (dragging: Boolean) -> Unit,
) : ItemTouchHelper.Callback() {

    /** The dock as a drop target for grid drags (see [DockDragController]). */
    interface DockZone {
        /** The dragged [item]'s centre is at window point ([x], [y]); true while that is over the dock. */
        fun hover(item: HomeItem, x: Float, y: Float): Boolean

        fun leave()

        /** True when releasing now puts the app into the dock. */
        fun canDrop(): Boolean

        /** Flies the floating copy into the open slot and pins the app there. */
        fun drop(item: HomeItem.App)
    }

    private val handler = Handler(Looper.getMainLooper())
    private var hoverTarget: HomeAdapter.Holder? = null
    private var hoverCenter = false
    private var mergeTarget: HomeAdapter.Holder? = null
    private var pending: Runnable? = null
    private var anchorX = 0f
    private var anchorY = 0f
    private var halo: View? = null
    private var overDock = false
    /** Released over an open dock slot: no recover animation, the copy lands in the dock instead. */
    private var toDock = false
    private val decelerate = DecelerateInterpolator()
    private val rvLoc = IntArray(2)
    private val overlayLoc = IntArray(2)

    override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int =
        makeMovementFlags(if (adapter.editMode) ALL_DIRECTIONS else 0, 0)

    override fun isLongPressDragEnabled() = false

    override fun isItemViewSwipeEnabled() = false

    override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false

    override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) = Unit

    override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, actionState: Int) {
        super.onSelectedChanged(vh, actionState)
        if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && vh is HomeAdapter.Holder) {
            layer.lift(vh.iconBox, vh.badge)
            vh.itemView.alpha = 0f
            onDragChanged(true)
        }
    }

    override fun getAnimationDuration(rv: RecyclerView, animationType: Int, animateDx: Float, animateDy: Float): Long {
        if (animationType == ItemTouchHelper.ANIMATION_TYPE_DRAG && overDock && dockZone.canDrop()) {
            toDock = true
            return 0
        }
        return super.getAnimationDuration(rv, animationType, animateDx, animateDy)
    }

    override fun onChildDraw(
        c: Canvas, rv: RecyclerView, vh: RecyclerView.ViewHolder,
        dX: Float, dY: Float, actionState: Int, isCurrentlyActive: Boolean,
    ) {
        if (toDock) return
        super.onChildDraw(c, rv, vh, dX, dY, actionState, isCurrentlyActive)
        if (actionState != ItemTouchHelper.ACTION_STATE_DRAG) return
        val h = vh as HomeAdapter.Holder
        val box = h.iconBox
        positionCopy(rv, h, dX, dY)
        if (!isCurrentlyActive) return
        val cx = vh.itemView.left + dX + box.left + box.width / 2f
        val cy = vh.itemView.top + dY + box.top + box.height / 2f
        val item = h.item
        rv.getLocationInWindow(rvLoc)
        if (item != null && dockZone.hover(item, rvLoc[0] + cx, rvLoc[1] + cy)) {
            if (!overDock) {
                overDock = true
                cancelPending()
                clearMerge()
                hoverTarget = null
                hoverCenter = false
            }
            return
        }
        if (overDock) {
            overDock = false
            dockZone.leave()
        }
        val target = findTarget(rv, vh, cx, cy)
        val center = target != null && isCenter(target, cx, cy)
        val restSlop = REST_SLOP_DP * rv.resources.displayMetrics.density
        // A finger crossing a cell edge on its way to the centre must not swap: the swap waits for it to rest.
        val stillMoving = !center && (abs(cx - anchorX) > restSlop || abs(cy - anchorY) > restSlop)
        if (target !== hoverTarget || center != hoverCenter || (stillMoving && pending != null)) {
            cancelPending()
            clearMerge()
            hoverTarget = target
            hoverCenter = center
            anchorX = cx
            anchorY = cy
            if (target != null) schedule(rv, vh, target, center)
        }
    }

    override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
        super.clearView(rv, vh)
        cancelPending()
        val h = vh as HomeAdapter.Holder
        if (toDock) {
            toDock = false
            overDock = false
            clearMerge()
            hoverTarget = null
            hoverCenter = false
            val app = h.item as? HomeItem.App
            if (app != null) dockZone.drop(app)
            // ItemTouchHelper is still finishing with this holder: the cell leaves the grid on the next turn.
            // It stays transparent; the remove animation sets its alpha back.
            rv.post {
                val at = adapter.items.indexOfFirst { it === app }
                if (at >= 0) adapter.removeAt(at)
                onDragChanged(false)
            }
            return
        }
        if (overDock) {
            overDock = false
            dockZone.leave()
        }
        layer.drop()
        h.itemView.alpha = 1f
        val merge = mergeTarget
        clearMerge()
        hoverTarget = null
        hoverCenter = false
        if (merge != null) {
            val from = vh.adapterPosition
            val to = merge.adapterPosition
            if (from != RecyclerView.NO_POSITION && to != RecyclerView.NO_POSITION && from != to) onMerge(from, to)
        }
        onDragChanged(false)
    }

    private fun positionCopy(rv: RecyclerView, h: HomeAdapter.Holder, dX: Float, dY: Float) {
        if (!layer.active) return
        rv.getLocationInWindow(rvLoc)
        overlay.getLocationInWindow(overlayLoc)
        layer.moveTo(
            rvLoc[0] - overlayLoc[0] + h.itemView.left + dX + h.iconBox.left,
            rvLoc[1] - overlayLoc[1] + h.itemView.top + dY + h.iconBox.top,
        )
    }

    private fun findTarget(rv: RecyclerView, vh: RecyclerView.ViewHolder, x: Float, y: Float): HomeAdapter.Holder? {
        for (i in 0 until rv.childCount) {
            val child = rv.getChildAt(i)
            if (child === vh.itemView) continue
            if (x >= child.left && x < child.right && y >= child.top && y < child.bottom) {
                return rv.getChildViewHolder(child) as? HomeAdapter.Holder
            }
        }
        return null
    }

    private fun isCenter(t: HomeAdapter.Holder, x: Float, y: Float): Boolean {
        val box = t.iconBox
        val bx = t.itemView.left + box.left + box.width / 2f
        val by = t.itemView.top + box.top + box.height / 2f
        return abs(x - bx) < box.width * CENTER_ZONE && abs(y - by) < box.height * CENTER_ZONE
    }

    private fun schedule(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: HomeAdapter.Holder, center: Boolean) {
        val canMerge = center && (vh as HomeAdapter.Holder).item is HomeItem.App
        val intoFolder = target.item is HomeItem.Folder
        if (canMerge && !intoFolder) showHalo(rv, target)
        val r = Runnable {
            pending = null
            if (center) {
                if (canMerge) {
                    mergeTarget = target
                    val s = if (intoFolder) FOLDER_SCALE else MERGE_ICON_SCALE
                    target.iconBox.animate().scaleX(s).scaleY(s).setDuration(140).start()
                    Haptics.tick(target.itemView.context)
                }
            } else {
                val from = vh.adapterPosition
                val to = target.adapterPosition
                if (from != RecyclerView.NO_POSITION && to != RecyclerView.NO_POSITION && from != to) adapter.move(from, to)
                hoverTarget = null
            }
        }
        pending = r
        handler.postDelayed(r, if (center) MERGE_DWELL_MS else SWAP_DWELL_MS)
    }

    private fun cancelPending() {
        pending?.let(handler::removeCallbacks)
        pending = null
    }

    private fun clearMerge() {
        mergeTarget?.iconBox?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(120)?.start()
        mergeTarget = null
        hideHalo()
    }

    /** Glass squircle under the floating copy, over the target cell; it grows for the whole merge dwell. */
    private fun showHalo(rv: RecyclerView, target: HomeAdapter.Holder) {
        hideHalo()
        val box = target.iconBox
        if (box.width == 0) return
        rv.getLocationInWindow(rvLoc)
        overlay.getLocationInWindow(overlayLoc)
        val v = View(overlay.context).apply {
            background = SquircleGlassDrawable()
            elevation = 20 * resources.displayMetrics.density
            pivotX = box.width / 2f
            pivotY = box.height / 2f
            translationX = (rvLoc[0] - overlayLoc[0] + target.itemView.left + box.left).toFloat()
            translationY = (rvLoc[1] - overlayLoc[1] + target.itemView.top + box.top).toFloat()
            alpha = 0f
        }
        val below = layer.view?.let(overlay::indexOfChild)?.takeIf { it >= 0 } ?: overlay.childCount
        overlay.addView(v, below, FrameLayout.LayoutParams(box.width, box.height))
        halo = v
        v.animate().alpha(1f).scaleX(HALO_SCALE).scaleY(HALO_SCALE)
            .setDuration(MERGE_DWELL_MS).setInterpolator(decelerate).start()
    }

    private fun hideHalo() {
        val v = halo ?: return
        halo = null
        v.animate().cancel()
        v.animate().alpha(0f).scaleX(1f).scaleY(1f).setDuration(120).withEndAction { overlay.removeView(v) }.start()
    }

    private companion object {
        const val ALL_DIRECTIONS = ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
        const val CENTER_ZONE = 0.36f
        const val MERGE_DWELL_MS = 280L
        const val HALO_SCALE = 1.26f
        const val MERGE_ICON_SCALE = 0.84f
        const val FOLDER_SCALE = 1.12f
        const val SWAP_DWELL_MS = 250L
        const val REST_SLOP_DP = 6f
    }
}
