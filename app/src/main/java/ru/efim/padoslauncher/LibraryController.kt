package ru.efim.padoslauncher

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.view.View
import android.view.ViewTreeObserver
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * «Все приложения»: category tiles, one opened category, or search results.
 * The activity only opens the panel, forwards the query and releases the views.
 */
class LibraryController(
    private val root: View,
    private val icons: IconCache,
    private val visibleApps: () -> List<AppInfo>,
    private val allApps: () -> List<AppInfo>,
    private val recent: () -> List<String>,
    private val onLaunch: (AppInfo, View) -> Unit,
    private val onMenu: (AppInfo, View) -> Unit,
    private val onDragOut: (AppInfo, View, Float, Float) -> Unit,
) {
    private val list: RecyclerView = root.findViewById(R.id.library_list)
    private val empty: TextView = root.findViewById(R.id.library_empty)
    private val bar: View = root.findViewById(R.id.library_category_bar)
    private val back: TextView = root.findViewById(R.id.library_back)
    private val title: TextView = root.findViewById(R.id.library_category_title)
    private val ru = java.util.Locale("ru")

    private val appsAdapter = AppAdapter(icons, onLaunch, onMenu, onDragOut)
    private val tilesAdapter = CategoryAdapter(icons, onLaunch, onMenu, onDragOut, ::openCategory)

    private var opened: AppCategory? = null
    private var query = ""
    private var pendingTiles: List<CategoryAdapter.Tile>? = null
    private var fitPreDraw: ViewTreeObserver.OnPreDrawListener? = null
    private var sizeWatch: View.OnLayoutChangeListener? = null

    val inCategory: Boolean get() = opened != null && query.isEmpty()
    val openedCategory: AppCategory? get() = opened

    init {
        list.itemAnimator = null
        back.setOnClickListener { showTiles() }
        showTiles()
    }

    fun filter(text: String) {
        query = text.trim().lowercase(ru)
        when {
            query.isNotEmpty() -> showSearch()
            opened != null -> showCategory(opened!!)
            else -> showTiles()
        }
        list.post {
            list.isVerticalFadingEdgeEnabled = list.canScrollVertically(1) || list.canScrollVertically(-1)
        }
    }

    /** System Back: leave the opened category first. True if the library itself should stay open. */
    fun onBack(): Boolean {
        if (!inCategory) return false
        showTiles()
        return true
    }

    fun release() {
        stopTileFit()
        pendingTiles = null
        list.adapter = null
    }

    /** After a rotation: keep the opened category and show the saved query. */
    fun restore(category: AppCategory?, text: String) {
        opened = category
        filter(text)
    }

    private fun openCategory(category: AppCategory) {
        opened = category
        showCategory(category)
    }

    private fun showTiles() {
        opened = null
        bar.visibility = View.GONE
        empty.visibility = View.GONE
        list.visibility = View.VISIBLE
        val span = if (land()) 4 else 2
        list.layoutManager = GridLayoutManager(root.context, span)
        list.setItemViewCacheSize(TILE_CACHE)
        val gap = root.resources.getDimensionPixelSize(R.dimen.library_tile_gap)
        list.setPadding(gap, list.paddingTop, gap, list.paddingBottom)
        val groups = AppCategories.grouped(visibleApps())
        val order = recent()
        val tiles = groups.map { (cat, apps) ->
            CategoryAdapter.Tile(cat, AppCategories.previewOrder(apps, order))
        }
        warmTiles(tiles)
        pendingTiles = tiles
        fitAndBindTiles()
    }

    private fun warmTiles(tiles: List<CategoryAdapter.Tile>) {
        for (tile in tiles) {
            val shown = if (tile.apps.size > 4) tile.apps.take(3) + tile.apps.drop(3).take(4) else tile.apps
            shown.forEach(icons::warm)
        }
    }

    /** Landscape keeps two rows; portrait shrinks tiles so three rows fit. Side never exceeds the column. */
    private fun tileSide(): Int? {
        if (list.width <= 0 || list.height <= 0) return null
        val density = root.resources.displayMetrics.density
        val label = (40 * density).toInt()
        val rows = if (land()) 2 else 3
        val span = if (land()) 4 else 2
        val itemPad = (8 * density).toInt()
        val column = ((list.width - list.paddingLeft - list.paddingRight) / span - itemPad).coerceAtLeast(1)
        return minOf(((list.height / rows) - label).coerceAtLeast(1), column)
    }

    private fun fitAndBindTiles() {
        val tiles = pendingTiles ?: return
        val side = tileSide()
        if (side != null && tilesLaidOut(side)) {
            applyTiles(tiles, side)
            stopFitWait()
            watchTileSize()
            return
        }
        if (side != null) applyTiles(tiles, side)
        waitForTileFit()
    }

    private fun applyTiles(tiles: List<CategoryAdapter.Tile>, side: Int) {
        tilesAdapter.maxSide = side
        tilesAdapter.submit(tiles)
        if (list.adapter !== tilesAdapter) list.adapter = tilesAdapter
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun refitBoundTiles(side: Int) {
        if (tilesAdapter.maxSide == side) return
        tilesAdapter.maxSide = side
        tilesAdapter.notifyDataSetChanged()
    }

    private fun waitForTileFit() {
        if (fitPreDraw != null) return
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val tiles = pendingTiles
                if (tiles == null || list.adapter === appsAdapter) {
                    stopFitWait()
                    return true
                }
                val side = tileSide() ?: return false
                if (list.adapter !== tilesAdapter || tilesAdapter.maxSide != side) {
                    if (list.adapter === tilesAdapter) refitBoundTiles(side)
                    else applyTiles(tiles, side)
                    list.requestLayout()
                    return false
                }
                if (!tilesLaidOut(side)) {
                    list.requestLayout()
                    return false
                }
                stopFitWait()
                watchTileSize()
                return true
            }
        }
        fitPreDraw = listener
        list.viewTreeObserver.addOnPreDrawListener(listener)
    }

    /** True when visible squares already match the fitted side, so the first shown frame is final. */
    private fun tilesLaidOut(side: Int): Boolean {
        if (list.adapter !== tilesAdapter) return false
        if (tilesAdapter.itemCount == 0) return true
        if (list.childCount == 0) return false
        for (i in 0 until list.childCount) {
            val square = list.getChildAt(i).findViewById<SquareFrame>(R.id.category_square) ?: return false
            val measured = minOf(square.width, square.height)
            if (measured <= 0 || measured > side) return false
        }
        return true
    }

    private fun watchTileSize() {
        if (sizeWatch != null) return
        val listener = View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (list.adapter !== tilesAdapter || pendingTiles == null) return@OnLayoutChangeListener
            if (right - left == oldRight - oldLeft && bottom - top == oldBottom - oldTop) return@OnLayoutChangeListener
            val side = tileSide() ?: return@OnLayoutChangeListener
            if (tilesAdapter.maxSide != side || !tilesLaidOut(side)) waitForTileFit()
        }
        sizeWatch = listener
        list.addOnLayoutChangeListener(listener)
    }

    private fun stopFitWait() {
        val listener = fitPreDraw ?: return
        val observer = list.viewTreeObserver
        if (observer.isAlive) observer.removeOnPreDrawListener(listener)
        fitPreDraw = null
    }

    private fun stopTileFit() {
        stopFitWait()
        sizeWatch?.let(list::removeOnLayoutChangeListener)
        sizeWatch = null
    }

    private fun showCategory(category: AppCategory) {
        stopTileFit()
        pendingTiles = null
        opened = category
        bar.visibility = View.VISIBLE
        empty.visibility = View.GONE
        list.visibility = View.VISIBLE
        title.text = root.context.getString(category.title)
        bindApps(AppCategories.grouped(visibleApps()).firstOrNull { it.first == category }?.second.orEmpty())
    }

    private fun showSearch() {
        stopTileFit()
        pendingTiles = null
        bar.visibility = View.GONE
        val hits = allApps().filter {
            it.label.lowercase(ru).contains(query) || it.pkg.contains(query)
        }
        if (hits.isEmpty()) {
            list.visibility = View.GONE
            empty.visibility = View.VISIBLE
            list.setItemViewCacheSize(APP_CACHE)
            list.adapter = appsAdapter
            appsAdapter.submit(emptyList())
        } else {
            empty.visibility = View.GONE
            list.visibility = View.VISIBLE
            bindApps(hits)
        }
    }

    private fun bindApps(apps: List<AppInfo>) {
        list.layoutManager = GridLayoutManager(root.context, root.resources.getInteger(R.integer.library_span))
        list.setItemViewCacheSize(APP_CACHE)
        list.setPadding(
            (12 * root.resources.displayMetrics.density).toInt(),
            list.paddingTop,
            (12 * root.resources.displayMetrics.density).toInt(),
            list.paddingBottom,
        )
        appsAdapter.submit(apps)
        list.adapter = appsAdapter
    }

    private fun land() =
        root.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    companion object {
        private const val TILE_CACHE = 12
        private const val APP_CACHE = 2
    }
}
