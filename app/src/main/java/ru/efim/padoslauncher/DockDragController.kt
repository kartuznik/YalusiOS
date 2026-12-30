package ru.efim.padoslauncher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView

/**
 * Finger drags into, out of and inside the pinned part of the dock, as in iPadOS.
 *
 * The dock is a plain LinearLayout, so room for an icon is an empty slot view whose width opens from 0;
 * while an icon that may land there hovers, the dock gets a light frame. A full dock (or a folder) opens
 * nothing and the copy goes back on release: no text anywhere.
 *
 * Grid drags stay with ItemTouchHelper and ask this class as their [HomeDragCallback.DockZone]. Drags that
 * start in the dock are run here: the activity hands over every touch event once [active]
 * (ItemTouchHelper cannot move a view between two containers, and the dock is not a RecyclerView).
 * Over the grid, an empty cell ([HomeAdapter.showGap]) opens where the icon would go.
 */
class DockDragController(
    private val dock: LinearLayout,
    private val grid: RecyclerView,
    private val homeAdapter: HomeAdapter,
    private val layer: DragLayer,
    private val overlay: android.widget.FrameLayout,
    private val host: Host,
) : HomeDragCallback.DockZone {

    /**
     * An app cell of the dock as built by the activity; [pinned] is false for «Недавние».
     * [external] marks an icon lifted from «Все приложения» (see [startExternal]): it has no dock cell to remove.
     */
    class Cell(
        val pkg: String,
        val pinned: Boolean,
        val box: View,
        val icon: ImageView,
        val minus: View?,
        val external: Boolean = false,
        /** Folder this app is being dragged out of, or 0. */
        val fromFolder: Long = 0L,
    ) {
        var wiggle: ObjectAnimator? = null
    }

    interface Host {
        /** Pinned apps shown in the dock, in order. */
        fun visiblePinned(): List<String>
        fun homeHas(pkg: String): Boolean
        fun homeFull(): Boolean

        /** Saves a new pinned order and rebuilds the dock. */
        fun commitDock(pinned: List<String>)
        fun saveHome()
        fun rebuildDock()

        /** A drag from «Все приложения» ended outside every zone: the library (or search) comes back. */
        fun showOrigin()

        /** Drops [pkg] onto the home cell at [index]: into a folder, or onto an app to make one. */
        fun mergeDrop(pkg: String, index: Int, fromFolder: Long, pinned: Boolean)

        /** The app left its folder and landed on the grid or in the dock. */
        fun leftFolder(pkg: String, folderId: Long, pinned: Boolean)

        /** Folder drag cancelled: the folder comes back and nothing is saved. */
        fun folderDragCancelled()
    }

    private val res = dock.resources
    private val density = res.displayMetrics.density
    private val gapPx = res.getDimensionPixelSize(R.dimen.dock_gap)
    private var cellSize = res.getDimensionPixelSize(R.dimen.dock_icon)
    private var slotWidth = cellSize + gapPx

    fun setCellSize(px: Int) {
        cellSize = px
        slotWidth = px + gapPx
    }
    private val handler = Handler(Looper.getMainLooper())
    private val decelerate = DecelerateInterpolator()
    private val loc = IntArray(2)

    private var slot: View? = null
    private var slotIndex = -1
    private var slotAnim: ValueAnimator? = null
    private val closingSlots = ArrayList<ValueAnimator>()
    private var glow: GradientDrawable? = null
    private var glowAnim: ValueAnimator? = null
    private var glowOn = false

    /** The app a grid drag would pin (null: nothing may land, or not over the dock). */
    private var zonePkg: String? = null

    private var src: Cell? = null
    private var srcIndex = -1
    private var swapped = false
    private var grabX = 0f
    private var grabY = 0f
    private var overDock = false
    private var landing = false
    private var pendingGap = -1
    private var mergeIndex = -1
    private var mergeReady = false
    private var mergePending = -1
    private var halo: View? = null
    private val mergeStep = Runnable { armMerge() }
    private val gapStep = Runnable {
        homeAdapter.showGap(pendingGap)
        pendingGap = -1
    }

    /** A drag that started in the dock is under way: the activity routes the touch stream to [onTouch]. */
    var active = false
        private set

    /** The dock is in flux (a drag, an open slot or a landing): rebuilding it now would pull views from under it. */
    val busy: Boolean get() = active || landing || slot != null

    // ---------- grid drags (ItemTouchHelper) ----------

    override fun hover(item: HomeItem, x: Float, y: Float): Boolean {
        if (!inDock(x, y)) {
            if (zonePkg != null || slot != null) leave()
            return false
        }
        val app = item as? HomeItem.App
        if (app == null || !canPin(app.pkg)) {
            zonePkg = null
            glow(false)
            closeSlot(animate = true)
            return true
        }
        zonePkg = app.pkg
        glow(true)
        openSlot(indexAt(x))
        return true
    }

    override fun leave() {
        zonePkg = null
        glow(false)
        closeSlot(animate = true)
    }

    override fun canDrop() = zonePkg != null && slot != null

    override         fun drop(item: HomeItem.App) {
        zonePkg = null
        land(pinnedWith(item.pkg, slotIndex), null)
    }

    // ---------- drags that start in the dock ----------

    /** Lifts [cell] at window point ([x], [y]); called from the cell's own touch listener. */
    fun start(cell: Cell, x: Float, y: Float) {
        if (active) return
        layer.finish()
        active = true
        src = cell
        srcIndex = if (cell.pinned) pinnedCells().indexOf(cell.box) else -1
        swapped = !cell.pinned
        overDock = true
        cell.icon.animate().cancel()
        cell.icon.scaleX = 1f
        cell.icon.scaleY = 1f
        layer.lift(cell.box, cell.minus)
        val o = layer.toOverlay(x, y)
        grabX = o.x - layer.left
        grabY = o.y - layer.top
        Haptics.tick(dock.context)
        if (cell.pinned) {
            glow(true)
            // Not from inside the cell's own touch dispatch: removing it there would break the dispatch.
            dock.post { if (src === cell) swapForSlot(cell) }
        } else {
            cell.box.alpha = 0f
        }
    }

    /**
     * Lifts an app from «Все приложения» or the search results ([cell].external): the copy comes from the icon,
     * there is no dock cell to remove and nothing to swap, the rest of the drag is the same.
     */
    fun startExternal(cell: Cell, x: Float, y: Float) {
        if (active) return
        layer.finish()
        active = true
        src = cell
        srcIndex = -1
        swapped = true
        overDock = false
        cell.icon.animate().cancel()
        layer.lift(cell.box, null)
        val o = layer.toOverlay(x, y)
        grabX = o.x - layer.left
        grabY = o.y - layer.top
        Haptics.tick(dock.context)
    }

    fun onTouch(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> move(ev.rawX, ev.rawY)
            MotionEvent.ACTION_UP -> release()
            MotionEvent.ACTION_CANCEL -> cancel()
        }
    }

    /**
     * Ends everything at once (pause, cancelled touch): a landing finishes, a drag goes back to where it
     * started with nothing saved.
     */
    fun cancel() {
        if (landing && !active) {
            layer.finish()
            return
        }
        handler.removeCallbacks(gapStep)
        pendingGap = -1
        homeAdapter.clearGap()
        clearMerge()
        val wasActive = active
        val folderDrag = src?.fromFolder ?: 0L
        active = false
        landing = false
        val cell = src
        src = null
        layer.drop()
        forget()
        cell?.box?.alpha = 1f
        if (wasActive) host.rebuildDock()
        if (folderDrag != 0L) host.folderDragCancelled()
    }

    /** The source cell leaves the dock and its place becomes the slot, so nothing moves under the finger. */
    private fun swapForSlot(cell: Cell) {
        if (swapped) return
        swapped = true
        val i = dock.indexOfChild(cell.box)
        if (i < 0) return
        cell.wiggle?.cancel()
        dock.removeView(cell.box)
        if (!overDock) return
        val v = slotView()
        dock.addView(v, i, LinearLayout.LayoutParams(slotWidth, cellSize))
        slot = v
        slotIndex = srcIndex
    }

    private fun move(x: Float, y: Float) {
        val cell = src ?: return
        if (!swapped) swapForSlot(cell)
        val o = layer.toOverlay(x, y)
        layer.moveTo(o.x - grabX, o.y - grabY)
        val c = layer.centerInWindow()
        if (inDock(c.x, c.y)) {
            if (!overDock) {
                overDock = true
                clearGap()
            }
            if (canPin(cell.pkg)) {
                glow(true)
                openSlot(indexAt(c.x))
            }
        } else {
            if (overDock) {
                overDock = false
                glow(false)
                closeSlot(animate = true)
            }
            if (!hoverMerge(cell, c.x, c.y)) hoverGrid(cell, c.x, c.y)
        }
    }

    /** Centre of a home app or folder, same zone and dwell as a drag that started on the home grid. */
    private fun hoverMerge(cell: Cell, x: Float, y: Float): Boolean {
        val index = mergeIndexAt(cell, x, y) ?: run {
            clearMerge()
            return false
        }
        clearGap()
        if (index == mergeIndex && (mergeReady || mergePending == index)) return true
        clearMerge()
        mergeIndex = index
        mergePending = index
        showHalo(index)
        handler.postDelayed(mergeStep, MERGE_DWELL_MS)
        return true
    }

    private fun armMerge() {
        mergePending = -1
        if (mergeIndex < 0) return
        mergeReady = true
        val holder = grid.findViewHolderForAdapterPosition(mergeIndex) as? HomeAdapter.Holder ?: return
        val scale = if (holder.item is HomeItem.Folder) 1.12f else 0.84f
        holder.iconBox.animate().scaleX(scale).scaleY(scale).setDuration(140).start()
        Haptics.tick(grid.context)
    }

    private fun mergeIndexAt(cell: Cell, x: Float, y: Float): Int? {
        if (!inGrid(x, y)) return null
        grid.getLocationInWindow(loc)
        val lx = x - loc[0]
        val ly = y - loc[1]
        val child = grid.findChildViewUnder(lx, ly) ?: return null
        val holder = grid.getChildViewHolder(child) as? HomeAdapter.Holder ?: return null
        val item = holder.item ?: return null
        if (item is HomeItem.App && item.pkg == cell.pkg) return null
        if (item is HomeItem.Folder && cell.fromFolder == item.id) return null
        val box = holder.iconBox
        val bx = child.left + box.left + box.width / 2f
        val by = child.top + box.top + box.height / 2f
        val zone = CENTER_ZONE
        if (kotlin.math.abs(lx - bx) >= box.width * zone || kotlin.math.abs(ly - by) >= box.height * zone) return null
        val pos = holder.bindingAdapterPosition
        return if (pos == RecyclerView.NO_POSITION) null else pos
    }

    private fun clearMerge() {
        handler.removeCallbacks(mergeStep)
        mergePending = -1
        if (mergeIndex >= 0) {
            (grid.findViewHolderForAdapterPosition(mergeIndex) as? HomeAdapter.Holder)
                ?.iconBox?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(120)?.start()
        }
        mergeIndex = -1
        mergeReady = false
        hideHalo()
    }

    private fun showHalo(index: Int) {
        hideHalo()
        val holder = grid.findViewHolderForAdapterPosition(index) as? HomeAdapter.Holder ?: return
        val box = holder.iconBox
        if (box.width == 0) return
        val gridLoc = IntArray(2)
        val overLoc = IntArray(2)
        grid.getLocationInWindow(gridLoc)
        overlay.getLocationInWindow(overLoc)
        val v = View(overlay.context).apply {
            background = SquircleGlassDrawable()
            elevation = 20 * resources.displayMetrics.density
            pivotX = box.width / 2f
            pivotY = box.height / 2f
            translationX = (gridLoc[0] - overLoc[0] + holder.itemView.left + box.left).toFloat()
            translationY = (gridLoc[1] - overLoc[1] + holder.itemView.top + box.top).toFloat()
            alpha = 0f
        }
        overlay.addView(v, android.widget.FrameLayout.LayoutParams(box.width, box.height))
        halo = v
        v.animate().alpha(1f).scaleX(1.26f).scaleY(1.26f).setDuration(MERGE_DWELL_MS).start()
    }

    private fun hideHalo() {
        val v = halo ?: return
        halo = null
        v.animate().cancel()
        v.animate().alpha(0f).setDuration(120).withEndAction { overlay.removeView(v) }.start()
    }

    private fun release() {
        val cell = src ?: return cancel()
        if (!swapped) swapForSlot(cell)
        handler.removeCallbacks(gapStep)
        pendingGap = -1
        active = false
        val c = layer.centerInWindow()
        // A quick drop opens the gap at once: the dwell only paces cells that move while the icon hovers.
        val movingOut = cell.fromFolder != 0L
        if (!(overDock && slot != null) && !mergeReady && homeAdapter.gapAt < 0 && inGrid(c.x, c.y) &&
            (movingOut || !host.homeHas(cell.pkg)) && !host.homeFull()
        ) {
            gapIndexAt(c.x, c.y)?.let(homeAdapter::showGap)
        }
        when {
            overDock && slot != null -> land(pinnedWith(cell.pkg, slotIndex), cell)
            mergeReady && mergeIndex >= 0 -> dropMerge(cell)
            homeAdapter.gapAt >= 0 -> dropOnGrid(cell)
            cell.pinned && inGrid(c.x, c.y) && host.homeHas(cell.pkg) -> unpinOnto(cell)
            // Only over the grid: anywhere else the library comes back, even for an app already on the home screen.
            cell.external && cell.fromFolder == 0L && host.homeHas(cell.pkg) && inGrid(c.x, c.y) -> flyToHome(cell)
            else -> flyBack(cell)
        }
    }

    private fun dropMerge(cell: Cell) {
        val index = mergeIndex
        landing = true
        glow(false)
        closeSlot(animate = true)
        clearMerge()
        layer.flyTo({ gridTarget(index) }) {
            landing = false
            src = null
            forget()
            host.mergeDrop(cell.pkg, index, cell.fromFolder, cell.pinned)
            layer.drop()
        }
    }

    /** An app already on the home screen (or in a folder) dragged from the library: the copy goes to its cell. */
    private fun flyToHome(cell: Cell) {
        landing = true
        glow(false)
        closeSlot(animate = true)
        layer.flyTo({ homeCellOf(cell.pkg) }) {
            landing = false
            src = null
            forget()
            layer.drop()
        }
    }

    /** The copy flies into the open slot; then the new order is saved and the dock rebuilt under it. */
    private fun land(next: List<String>, cell: Cell? = src) {
        landing = true
        glow(false)
        val fromFolder = cell?.fromFolder ?: 0L
        val pkg = cell?.pkg
        layer.flyTo({ slotTarget() }) {
            landing = false
            src = null
            forget()
            host.commitDock(next)
            if (fromFolder != 0L && pkg != null) host.leftFolder(pkg, fromFolder, pinned = false)
            layer.drop()
        }
    }

    /** Into the grid's empty cell; a pinned app leaves the dock, a recent one just gets a home cell too. */
    private fun dropOnGrid(cell: Cell) {
        val gap = homeAdapter.gapAt
        landing = true
        glow(false)
        closeSlot(animate = true)
        whenGridReady(gap) {
            layer.flyTo({ gridTarget(gap) }) {
                landing = false
                src = null
                homeAdapter.fillGap(HomeItem.App(cell.pkg))
                host.saveHome()
                forget()
                if (cell.fromFolder != 0L) host.leftFolder(cell.pkg, cell.fromFolder, cell.pinned)
                else if (cell.pinned) host.commitDock(host.visiblePinned() - cell.pkg) else host.rebuildDock()
                layer.drop()
            }
        }
    }

    /**
     * A gap opened on release is not laid out yet, so its cell has no place to fly to. Runs [action] once the
     * grid has laid it out (the copy would otherwise fade out with nowhere to land).
     */
    private fun whenGridReady(position: Int, action: () -> Unit) {
        if (!grid.isLayoutRequested && gridTarget(position) != null) {
            action()
            return
        }
        grid.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                grid.viewTreeObserver.removeOnPreDrawListener(this)
                action()
                return true
            }
        })
        grid.requestLayout()
    }

    /** A pinned app that is already on the home screen: it only leaves the dock, onto its own cell. */
    private fun unpinOnto(cell: Cell) {
        landing = true
        layer.flyTo({ homeCellOf(cell.pkg) }) {
            landing = false
            src = null
            forget()
            host.commitDock(host.visiblePinned() - cell.pkg)
            layer.drop()
        }
    }

    private fun flyBack(cell: Cell) {
        clearGap()
        landing = true
        if (cell.pinned) {
            glow(false)
            openSlot(srcIndex)
            layer.flyTo({ slotTarget() }) {
                landing = false
                src = null
                forget()
                host.rebuildDock()
                layer.drop()
            }
        } else {
            glow(false)
            closeSlot(animate = true)
            // Released outside the zones: an external icon flies back into the library, which comes back first.
            if (cell.external) host.showOrigin()
            if (cell.fromFolder != 0L) host.folderDragCancelled()
            layer.flyTo({ layer.rectOf(cell.box) }) {
                landing = false
                src = null
                forget()
                cell.box.alpha = 1f
                layer.drop()
                host.rebuildDock()
            }
        }
    }

    // ---------- grid gap ----------

    private fun hoverGrid(cell: Cell, x: Float, y: Float) {
        if ((cell.fromFolder == 0L && host.homeHas(cell.pkg)) || host.homeFull()) return
        val target = gapIndexAt(x, y)
        if (target == null) {
            clearGap()
            return
        }
        if (target == homeAdapter.gapAt) {
            handler.removeCallbacks(gapStep)
            pendingGap = -1
            return
        }
        if (target == pendingGap) return
        pendingGap = target
        handler.removeCallbacks(gapStep)
        handler.postDelayed(gapStep, GAP_DWELL_MS)
    }

    private fun clearGap() {
        handler.removeCallbacks(gapStep)
        pendingGap = -1
        homeAdapter.clearGap()
    }

    /** Item index the icon would take at window point ([x], [y]): before or after the cell under it. */
    private fun gapIndexAt(x: Float, y: Float): Int? {
        if (!inGrid(x, y)) return null
        grid.getLocationInWindow(loc)
        val lx = x - loc[0]
        val ly = y - loc[1]
        // Between two rows there is no cell under the finger: the nearest visible cell takes it.
        val child = grid.findChildViewUnder(lx, ly) ?: nearestCell(lx, ly) ?: return homeAdapter.items.size
        val pos = grid.getChildAdapterPosition(child)
        if (pos == RecyclerView.NO_POSITION) return null
        val gap = homeAdapter.gapAt
        if (pos == gap) return gap
        val real = if (gap in 0 until pos) pos - 1 else pos
        // x / y include the translation of a cell that is sliding during an animation; left / top do not.
        return if (lx < child.x + child.width / 2f) real else real + 1
    }

    private fun nearestCell(lx: Float, ly: Float): View? {
        var best: View? = null
        var bestD = Float.MAX_VALUE
        for (i in 0 until grid.childCount) {
            val v = grid.getChildAt(i)
            if (v.visibility != View.VISIBLE || grid.getChildAdapterPosition(v) == RecyclerView.NO_POSITION) continue
            val dx = v.x + v.width / 2f - lx
            val dy = v.y + v.height / 2f - ly
            val d = dx * dx + dy * dy
            if (d < bestD) {
                bestD = d
                best = v
            }
        }
        return best
    }

    private fun inGrid(x: Float, y: Float): Boolean {
        grid.getLocationInWindow(loc)
        return x >= loc[0] && x < loc[0] + grid.width && y >= loc[1] && y < loc[1] + grid.height
    }

    private fun gridTarget(position: Int): RectF? {
        val h = grid.findViewHolderForAdapterPosition(position) as? HomeAdapter.Holder ?: return null
        return layer.rectOf(h.iconBox)
    }

    private fun homeCellOf(pkg: String): RectF? {
        for (i in 0 until grid.childCount) {
            val h = grid.getChildViewHolder(grid.getChildAt(i)) as? HomeAdapter.Holder ?: continue
            val item = h.item
            if ((item is HomeItem.App && item.pkg == pkg) || (item is HomeItem.Folder && pkg in item.apps)) {
                return layer.rectOf(h.iconBox)
            }
        }
        return null
    }

    // ---------- dock slot and frame ----------

    private fun canPin(pkg: String): Boolean {
        val pinned = host.visiblePinned()
        return pkg in pinned || pinned.size < LayoutPrefs.DOCK_MAX
    }

    private fun pinnedWith(pkg: String, index: Int): List<String> =
        host.visiblePinned().filter { it != pkg }.toMutableList().apply { add(index.coerceIn(0, size), pkg) }

    private fun inDock(x: Float, y: Float): Boolean {
        dock.getLocationInWindow(loc)
        val m = ZONE_DP * density
        return x >= loc[0] - m && x <= loc[0] + dock.width + m && y >= loc[1] - m && y <= loc[1] + dock.height + m
    }

    private fun pinnedCells(): List<View> =
        (0 until dock.childCount).map(dock::getChildAt).filter { (it.tag as? Cell)?.pinned == true }

    /** Insertion index among the pinned cells: how many of them lie left of window x. */
    private fun indexAt(x: Float): Int = pinnedCells().count {
        it.getLocationInWindow(loc)
        loc[0] + it.width / 2f < x
    }

    /** Child index for a slot before the [index]-th pinned cell, or right after the pinned part. */
    private fun childIndexFor(index: Int): Int {
        var seen = 0
        var after = 0
        for (i in 0 until dock.childCount) {
            val v = dock.getChildAt(i)
            if ((v.tag as? Cell)?.pinned == true) {
                if (seen == index) return i
                seen++
                after = i + 1
            } else if (v.tag === SLOT) {
                after = i + 1
            }
        }
        return after
    }

    private fun slotView() = View(dock.context).apply { tag = SLOT }

    private fun openSlot(index: Int) {
        if (slot != null && slotIndex == index) return
        closeSlot(animate = true)
        val v = slotView()
        dock.addView(v, childIndexFor(index), LinearLayout.LayoutParams(0, cellSize))
        slot = v
        slotIndex = index
        slotAnim = resize(v, 0, slotWidth, null)
    }

    private fun closeSlot(animate: Boolean) {
        val v = slot ?: return
        slot = null
        slotIndex = -1
        slotAnim?.cancel()
        slotAnim = null
        if (!animate) {
            dock.removeView(v)
            return
        }
        var anim: ValueAnimator? = null
        anim = resize(v, v.layoutParams.width, 0) {
            dock.removeView(v)
            closingSlots.remove(anim)
        }
        closingSlots += anim
    }

    private fun resize(v: View, from: Int, to: Int, end: (() -> Unit)?): ValueAnimator =
        ValueAnimator.ofInt(from, to).setDuration(SLOT_MS).apply {
            interpolator = decelerate
            addUpdateListener {
                v.layoutParams.width = it.animatedValue as Int
                v.requestLayout()
            }
            if (end != null) {
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = end()
                })
            }
            start()
        }

    /** Where an icon in the slot will sit, in overlay coordinates (centred, so a growing slot is followed). */
    private fun slotTarget(): RectF? {
        val v = slot ?: return null
        val r = layer.rectOf(v)
        val half = cellSize / 2f
        return RectF(r.centerX() - half, r.centerY() - half, r.centerX() + half, r.centerY() + half)
    }

    private fun glow(on: Boolean) {
        if (glowOn == on) return
        glowOn = on
        val d = glow ?: GradientDrawable().apply {
            cornerRadius = DOCK_RADIUS_DP * density
            setColor(GLOW_FILL)
            setStroke((1.2f * density).toInt().coerceAtLeast(1), GLOW_STROKE)
            alpha = 0
        }.also {
            glow = it
            dock.foreground = it
        }
        glowAnim?.cancel()
        glowAnim = ValueAnimator.ofInt(d.alpha, if (on) 255 else 0).setDuration(GLOW_MS).apply {
            addUpdateListener { d.alpha = it.animatedValue as Int }
            start()
        }
    }

    /** Forgets slots and the frame before the dock is rebuilt (the rebuild removes the views themselves). */
    private fun forget() {
        slotAnim?.cancel()
        slotAnim = null
        closingSlots.toList().forEach { it.cancel() }
        closingSlots.clear()
        slot = null
        slotIndex = -1
        zonePkg = null
        overDock = false
        glowAnim?.cancel()
        glowAnim = null
        glowOn = false
        glow = null
        dock.foreground = null
    }

    private companion object {
        val SLOT = Any()
        const val ZONE_DP = 20f
        const val SLOT_MS = 160L
        const val GLOW_MS = 140L
        const val GAP_DWELL_MS = 250L
        const val CENTER_ZONE = 0.36f
        const val MERGE_DWELL_MS = 280L
        const val DOCK_RADIUS_DP = 30f
        const val GLOW_FILL = 0x14FFFFFF
        const val GLOW_STROKE = 0x59FFFFFF
    }
}
