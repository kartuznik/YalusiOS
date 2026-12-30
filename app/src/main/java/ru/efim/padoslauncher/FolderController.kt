package ru.efim.padoslauncher

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Canvas
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.hypot

/**
 * Open-folder overlay: editable title, glass panel with the folder's apps plus an «Добавить» tile,
 * which swaps the grid for an app checklist. Changes are written straight into the [HomeItem.Folder];
 * [Callbacks.onFolderChanged] lets the activity persist and normalise the home grid.
 *
 * [dockTop] is the dock's top edge in this overlay's coordinates: the panel is kept clear of it.
 */
class FolderController(
    private val activity: Activity,
    private val root: View,
    private val icons: IconCache,
    private val resolve: (String) -> AppInfo?,
    private val allApps: () -> List<AppInfo>,
    private val dockTop: () -> Int,
    private val callbacks: Callbacks,
    /** The activity's drag copy: a reordered app is lifted into it (see [FolderDragCallback]). */
    private val layer: DragLayer,
) {
    interface Callbacks {
        fun onFolderLaunch(info: AppInfo, from: View)
        fun onFolderAppLongPress(folder: HomeItem.Folder, info: AppInfo, anchor: View)

        /** Phase 2 of the hold on an app inside the folder: edit mode, the folder stays open. */
        fun onFolderAppEdit()
        fun onFolderAppRemove(folder: HomeItem.Folder, info: AppInfo)
        fun onFolderChanged(folder: HomeItem.Folder)

        /** A tap on the folder's empty space (or outside it) in edit mode: edit mode ends, the folder stays. */
        fun onFolderEditExit()

        /** The finger left the folder panel while holding an app: the same touch carries it onto home or the dock. */
        fun onFolderAppDragOut(folder: HomeItem.Folder, info: AppInfo, icon: View, x: Float, y: Float)
    }

    private val title: EditText = root.findViewById(R.id.folder_title)
    private val header: View = root.findViewById(R.id.folder_header)
    private val panel: View = root.findViewById(R.id.folder_panel)
    private val column: View = root.findViewById(R.id.folder_column)
    private val grid: MaxHeightRecyclerView = root.findViewById(R.id.folder_list)
    private val pick: MaxHeightRecyclerView = root.findViewById(R.id.folder_pick)
    private val done: TextView = root.findViewById(R.id.folder_done)
    private val decelerate = DecelerateInterpolator()
    private val density = activity.resources.displayMetrics.density

    var folder: HomeItem.Folder? = null
        private set

    val isOpen: Boolean get() = root.visibility == View.VISIBLE

    /** Home edit mode: icons inside the folder wiggle and get a «−» that takes them out in one tap. */
    var editMode = false
        @SuppressLint("NotifyDataSetChanged")
        set(value) {
            if (field == value) return
            field = value
            gridAdapter.notifyDataSetChanged()
        }

    var badges: Map<String, Int> = emptyMap()
        @SuppressLint("NotifyDataSetChanged")
        set(value) {
            if (field == value) return
            field = value
            if (isOpen) gridAdapter.notifyDataSetChanged()
        }

    private val gridAdapter = FolderAdapter()
    private var wigglePaused = false
    private val dragHelper = ItemTouchHelper(FolderDragCallback())
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop
    private var emptyDownX = 0f
    private var emptyDownY = 0f
    private var emptyTap = false
    private val pickAdapter = PickAdapter(
        icons,
        isChecked = { info -> folder?.apps?.contains(info.pkg) == true },
        onToggle = { info ->
            folder?.let { f ->
                if (!f.apps.remove(info.pkg)) f.apps.add(info.pkg)
                callbacks.onFolderChanged(f)
            }
        },
    )

    init {
        panel.background = GlassDrawable.panel(activity, 34f)
        Accent.links(done)
        Accent.input(title)
        root.setOnClickListener {
            if (editMode) callbacks.onFolderEditExit()
            close()
        }
        panel.setOnClickListener { if (editMode) callbacks.onFolderEditExit() }
        grid.layoutManager = GridLayoutManager(activity, COLUMNS)
        grid.adapter = gridAdapter
        grid.itemAnimator = null
        dragHelper.attachToRecyclerView(grid)
        // A still tap on the grid's empty space (no cell under it) leaves edit mode; the grid's own children take the rest.
        grid.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        emptyDownX = e.x
                        emptyDownY = e.y
                        emptyTap = editMode && rv.findChildViewUnder(e.x, e.y) == null
                    }
                    MotionEvent.ACTION_MOVE ->
                        if (hypot(e.x - emptyDownX, e.y - emptyDownY) > slop) emptyTap = false
                    MotionEvent.ACTION_UP -> if (emptyTap) {
                        emptyTap = false
                        // After the touch: changing edit mode rebinds the grid, which must not happen mid-dispatch.
                        rv.post { if (editMode) callbacks.onFolderEditExit() }
                    }
                    MotionEvent.ACTION_CANCEL -> emptyTap = false
                }
                return false
            }
        })
        pick.layoutManager = LinearLayoutManager(activity)
        pick.adapter = pickAdapter
        done.setOnClickListener { showGrid() }
        title.setOnFocusChangeListener { _, focused -> if (focused) title.post { title.selectAll() } }
        title.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                commitTitle()
                hideKeyboard()
                title.clearFocus()
                true
            } else {
                false
            }
        }
        root.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) root.post(::fitToWindow)
        }
    }

    fun refreshAccent() {
        Accent.links(done)
        Accent.input(title)
    }

    fun open(f: HomeItem.Folder, edit: Boolean) {
        handedOff = false
        folder = f
        editMode = edit
        title.setText(f.title)
        title.clearFocus()
        showGrid()
        fitToWindow()
        root.animate().cancel()
        root.visibility = View.VISIBLE
        root.alpha = 0f
        column.scaleX = 0.88f
        column.scaleY = 0.88f
        root.animate().alpha(1f).setDuration(200).setInterpolator(decelerate).start()
        column.animate().scaleX(1f).scaleY(1f).setDuration(240).setInterpolator(decelerate).start()
    }

    /** Hides the open folder without saving a removal: the app is still in the folder until the drop lands. */
    fun hideForDrag() {
        root.animate().cancel()
        root.visibility = View.GONE
        root.alpha = 1f
        hideKeyboard()
    }

    fun restoreAfterDrag(f: HomeItem.Folder, edit: Boolean) {
        if (f.apps.size < 2) return
        open(f, edit)
    }

    fun close(animate: Boolean = true) {
        if (!isOpen) return
        commitTitle()
        hideKeyboard()
        title.clearFocus()
        val f = folder
        folder = null
        f?.let(callbacks::onFolderChanged)
        root.animate().cancel()
        if (!animate) {
            root.visibility = View.GONE
            return
        }
        column.animate().scaleX(0.92f).scaleY(0.92f).setDuration(150).start()
        root.animate().alpha(0f).setDuration(150).withEndAction { root.visibility = View.GONE }.start()
    }

    fun pauseWiggle() {
        wigglePaused = true
        stopVisibleWiggles()
    }

    fun resumeWiggle() {
        wigglePaused = false
        if (editMode && isOpen) startVisibleWiggles()
    }

    private fun stopVisibleWiggles() {
        for (i in 0 until grid.childCount) {
            (grid.getChildViewHolder(grid.getChildAt(i)) as? FolderAdapter.Holder)?.let(gridAdapter::stopVisible)
        }
    }

    private fun startVisibleWiggles() {
        for (i in 0 until grid.childCount) {
            val h = grid.getChildViewHolder(grid.getChildAt(i)) as? FolderAdapter.Holder ?: continue
            gridAdapter.startVisible(h, h.bindingAdapterPosition.coerceAtLeast(0))
        }
    }

    private val panelLoc = IntArray(2)
    private var handedOff = false

    private fun outsidePanel(e: MotionEvent): Boolean {
        panel.getLocationInWindow(panelLoc)
        return e.rawX < panelLoc[0] || e.rawX >= panelLoc[0] + panel.width ||
            e.rawY < panelLoc[1] || e.rawY >= panelLoc[1] + panel.height
    }

    /** True once the finger is outside the folder panel and the activity has taken the drag. */
    private fun maybeDragOut(h: FolderAdapter.Holder, e: MotionEvent): Boolean {
        if (handedOff || !outsidePanel(e)) return handedOff
        val f = folder ?: return false
        val info = h.app ?: return false
        handedOff = true
        callbacks.onFolderAppDragOut(f, info, h.icon, e.rawX, e.rawY)
        return true
    }

    /** Re-reads the folder after outside changes; a folder down to one app no longer exists, so it closes. */
    fun refresh() {
        val f = folder ?: return
        if (f.apps.size < 2) {
            folder = null
            root.animate().cancel()
            root.animate().alpha(0f).setDuration(150).withEndAction { root.visibility = View.GONE }.start()
            hideKeyboard()
        } else {
            gridAdapter.submit(f.apps.mapNotNull(resolve))
            if (pick.visibility == View.VISIBLE) pickAdapter.notifyItemRangeChanged(0, pickAdapter.itemCount)
        }
    }

    /**
     * The column is centred, so it may grow by twice its distance to the dock (minus a gap);
     * the title row, the panel padding and the margin between them come out of that budget.
     */
    private fun fitToWindow() {
        val h = root.height
        if (h == 0) return
        val centerY = (h + root.paddingTop - root.paddingBottom) / 2
        val bottomLimit = minOf(dockTop(), h - root.paddingBottom) - (DOCK_GAP_DP * density).toInt()
        val columnMax = 2 * (bottomLimit - centerY)
        val chrome = header.height.takeIf { it > 0 } ?: (44 * density).toInt()
        val panelChrome = panel.paddingTop + panel.paddingBottom + (12 * density).toInt()
        val listMax = (columnMax - chrome - panelChrome).coerceAtLeast((120 * density).toInt())
        grid.maxHeightPx = listMax
        pick.maxHeightPx = listMax
        grid.requestLayout()
        pick.requestLayout()
    }

    private fun showGrid() {
        pick.visibility = View.GONE
        done.visibility = View.GONE
        grid.visibility = View.VISIBLE
        gridAdapter.submit(folder?.apps.orEmpty().mapNotNull(resolve))
    }

    private fun showPicker() {
        val f = folder ?: return
        pickAdapter.submit(allApps().sortedByDescending { it.pkg in f.apps })
        grid.visibility = View.GONE
        pick.visibility = View.VISIBLE
        done.visibility = View.VISIBLE
        pick.scrollToPosition(0)
    }

    /** «Переименовать» from the folder's menu: the title takes the focus, all selected, with the keyboard. */
    fun editTitle() {
        if (!isOpen) return
        title.post {
            title.requestFocus()
            title.selectAll()
            activity.getSystemService(InputMethodManager::class.java).showSoftInput(title, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun commitTitle() {
        val f = folder ?: return
        f.title = title.text.toString().trim().ifEmpty { activity.getString(R.string.folder_default) }
    }

    private fun hideKeyboard() =
        activity.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(title.windowToken, 0)

    private inner class FolderAdapter : RecyclerView.Adapter<FolderAdapter.Holder>() {
        private var apps: MutableList<AppInfo> = mutableListOf()

        fun submit(list: List<AppInfo>) {
            apps = list.toMutableList()
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

        /** Reorder while dragging: the cells swap and both moved holders get their app for the new position. */
        fun move(from: Int, to: Int) {
            apps.add(to, apps.removeAt(from))
            notifyItemMoved(from, to)
            notifyItemRangeChanged(minOf(from, to), kotlin.math.abs(to - from) + 1)
        }

        fun appCount() = apps.size

        fun pkgAt(index: Int) = apps[index].pkg

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val box: View = view.findViewById(R.id.icon_box)
            val icon: ImageView = view.findViewById(R.id.icon)
            val badge: ImageView = view.findViewById(R.id.badge)
            val label: TextView = view.findViewById(R.id.label)
            val count: TextView = view.findViewById(R.id.notif_badge)
            var app: AppInfo? = null
            var wiggle: ObjectAnimator? = null
        }

        override fun getItemCount() = apps.size + 1

        override fun getItemViewType(position: Int) = if (position < apps.size) TYPE_APP else TYPE_ADD

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_folder_app, parent, false)
            val h = Holder(view)
            if (viewType == TYPE_ADD) {
                h.icon.setImageResource(R.drawable.folder_add_tile)
                h.label.setText(R.string.folder_add)
                view.setOnClickListener { showPicker() }
                PressSpring.attach(view, h.box)
            } else {
                view.setOnClickListener { if (!editMode) h.app?.let { callbacks.onFolderLaunch(it, h.icon) } }
                h.badge.setOnClickListener {
                    val f = folder
                    val info = h.app
                    if (f != null && info != null) callbacks.onFolderAppRemove(f, info)
                }
                // Same two-phase hold as the home grid. In edit mode a still hold of EDIT_PICKUP_MS, or a move past
                // the slop, picks the app up for reordering (only inside the folder's own cells, not «Добавить»).
                val press = TwoPhasePress(
                    view,
                    onMenu = {
                        PressSpring.release(h.box)
                        val f = folder
                        val info = h.app
                        if (f != null && info != null) callbacks.onFolderAppLongPress(f, info, h.box)
                    },
                    onEdit = { callbacks.onFolderAppEdit() },
                )
                var downX = 0f
                var downY = 0f
                var dragging = false
                val pickup = Runnable {
                    if (editMode && !dragging) {
                        dragging = true
                        Haptics.longPress(view.context)
                        dragHelper.startDrag(h)
                    }
                }
                PressSpring.attach(view, h.box, onTouch = { e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = e.rawX
                            downY = e.rawY
                            dragging = false
                            view.removeCallbacks(pickup)
                            if (editMode) view.postDelayed(pickup, HomeAdapter.EDIT_PICKUP_MS) else press.down(e)
                            false
                        }
                        MotionEvent.ACTION_MOVE -> when {
                            dragging -> {
                                maybeDragOut(h, e)
                                true
                            }
                            hypot(e.rawX - downX, e.rawY - downY) <= slop -> press.handle(e)
                            outsidePanel(e) && (editMode || press.phase != TwoPhasePress.IDLE) -> {
                                dragging = maybeDragOut(h, e)
                                true
                            }
                            editMode -> {
                                view.removeCallbacks(pickup)
                                dragging = true
                                dragHelper.startDrag(h)
                                true
                            }
                            else -> press.handle(e)
                        }
                        MotionEvent.ACTION_CANCEL -> dragging || press.phase != TwoPhasePress.IDLE
                        else -> {
                            view.removeCallbacks(pickup)
                            press.handle(e) || dragging
                        }
                    }
                })
            }
            return h
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            if (position >= apps.size) return
            val info = apps[position]
            h.app = info
            h.label.text = info.label
            h.icon.contentDescription = info.label
            icons.load(info, h.icon)
            h.badge.visibility = if (editMode) View.VISIBLE else View.GONE
            Badges.bind(h.count, badges[info.pkg] ?: 0, hidden = editMode)
            if (editMode && !wigglePaused) startWiggle(h, position) else stopWiggle(h)
        }

        override fun onViewRecycled(h: Holder) = stopWiggle(h)

        fun stopVisible(h: Holder) = stopWiggle(h)

        fun startVisible(h: Holder, position: Int) = startWiggle(h, position)

        private fun startWiggle(h: Holder, position: Int) {
            if (h.wiggle != null) return
            h.wiggle = ObjectAnimator.ofFloat(h.box, View.ROTATION, -HomeAdapter.WIGGLE_DEG, HomeAdapter.WIGGLE_DEG).apply {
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
            h.box.rotation = 0f
        }
    }

    /**
     * Reordering inside the open folder, edit mode only. ItemTouchHelper swaps the cells under the finger; the
     * dragged copy is the activity's [DragLayer] copy without «−». «Добавить» is neither a source nor a target,
     * and the new order goes to [Callbacks.onFolderChanged] once the drop settles.
     */
    private inner class FolderDragCallback : ItemTouchHelper.Callback() {
        private val loc = IntArray(2)

        override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int {
            val isApp = vh.adapterPosition in 0 until gridAdapter.appCount()
            return if (editMode && isApp) makeMovementFlags(ALL_DIRECTIONS, 0) else 0
        }

        override fun canDropOver(rv: RecyclerView, current: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) =
            target.adapterPosition in 0 until gridAdapter.appCount()

        override fun isLongPressDragEnabled() = false

        override fun isItemViewSwipeEnabled() = false

        override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
            val from = vh.adapterPosition
            val to = target.adapterPosition
            val f = folder ?: return false
            if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION || from == to) return false
            if (from >= gridAdapter.appCount() || to >= gridAdapter.appCount()) return false
            val fromPkg = gridAdapter.pkgAt(from)
            val toPkg = gridAdapter.pkgAt(to)
            val fromIndex = f.apps.indexOf(fromPkg)
            val toIndex = f.apps.indexOf(toPkg)
            if (fromIndex < 0 || toIndex < 0) return false
            f.apps.add(toIndex, f.apps.removeAt(fromIndex))
            gridAdapter.move(from, to)
            return true
        }

        override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) = Unit

        override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(vh, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && vh is FolderAdapter.Holder) {
                layer.lift(vh.box, vh.badge)
                vh.itemView.alpha = 0f
            }
        }

        override fun onChildDraw(
            c: Canvas, rv: RecyclerView, vh: RecyclerView.ViewHolder,
            dX: Float, dY: Float, actionState: Int, isCurrentlyActive: Boolean,
        ) {
            super.onChildDraw(c, rv, vh, dX, dY, actionState, isCurrentlyActive)
            if (actionState != ItemTouchHelper.ACTION_STATE_DRAG || !layer.active) return
            val h = vh as? FolderAdapter.Holder ?: return
            if (!handedOff) {
                rv.getLocationInWindow(loc)
                val fx = loc[0] + h.itemView.left + dX + h.itemView.width / 2f
                val fy = loc[1] + h.itemView.top + dY + h.itemView.height / 2f
                panel.getLocationInWindow(panelLoc)
                val outside = fx < panelLoc[0] || fx >= panelLoc[0] + panel.width ||
                    fy < panelLoc[1] || fy >= panelLoc[1] + panel.height
                val f = folder
                val info = h.app
                if (outside && f != null && info != null) {
                    handedOff = true
                    callbacks.onFolderAppDragOut(f, info, h.icon, fx, fy)
                }
            }
            if (handedOff) return
            rv.getLocationInWindow(loc)
            val p = layer.toOverlay(
                loc[0] + h.itemView.left + dX + h.box.left,
                loc[1] + h.itemView.top + dY + h.box.top,
            )
            layer.moveTo(p.x, p.y)
        }

        override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
            super.clearView(rv, vh)
            vh.itemView.alpha = 1f
            if (handedOff) {
                handedOff = false
                return
            }
            if (vh is FolderAdapter.Holder && layer.active) {
                val box = vh.box
                layer.flyTo({ layer.rectOf(box) }) { layer.drop() }
            }
            // After the touch settles: saving rebinds the home grid and this folder's list.
            rv.post { folder?.let(callbacks::onFolderChanged) }
        }
    }

    private companion object {
        const val ALL_DIRECTIONS = ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
        const val COLUMNS = 3
        const val TYPE_APP = 0
        const val TYPE_ADD = 1
        const val DOCK_GAP_DP = 16
    }
}
