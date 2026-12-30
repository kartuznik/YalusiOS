package ru.efim.padoslauncher

import android.content.res.Configuration
import android.view.View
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
        list.layoutManager = tileLayout(span)
        val gap = root.resources.getDimensionPixelSize(R.dimen.library_tile_gap)
        list.setPadding(gap, list.paddingTop, gap, list.paddingBottom)
        val groups = AppCategories.grouped(visibleApps())
        val order = recent()
        val tiles = groups.map { (cat, apps) ->
            CategoryAdapter.Tile(cat, AppCategories.previewOrder(apps, order))
        }
        warmTiles(tiles)
        tilesAdapter.submit(tiles)
        list.adapter = tilesAdapter
        fitTiles()
    }

    /** One extra row below the fold, so the first scroll only moves tiles that are already built. */
    private fun tileLayout(span: Int) = object : GridLayoutManager(root.context, span) {
        override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
            val rows = if (land()) 2 else 3
            val row = if (list.height > 0) (list.height / rows).coerceAtLeast(1)
            else (280 * root.resources.displayMetrics.density).toInt()
            extraLayoutSpace[0] = 0
            extraLayoutSpace[1] = row
        }
    }

    private fun warmTiles(tiles: List<CategoryAdapter.Tile>) {
        for (tile in tiles) {
            val shown = if (tile.apps.size > 4) tile.apps.take(3) + tile.apps.drop(3).take(4) else tile.apps
            shown.forEach(icons::warm)
        }
    }

    /** Landscape keeps two rows; portrait shrinks tiles so three rows fit. Side never exceeds the column. */
    private fun fitTiles() {
        list.post {
            if (list.adapter !== tilesAdapter) return@post
            if (list.height <= 0 || list.width <= 0) {
                fitTiles()
                return@post
            }
            val density = root.resources.displayMetrics.density
            val label = (40 * density).toInt()
            val rows = if (land()) 2 else 3
            val span = if (land()) 4 else 2
            val itemPad = (8 * density).toInt()
            val column = ((list.width - list.paddingLeft - list.paddingRight) / span - itemPad).coerceAtLeast(1)
            val side = minOf(((list.height / rows) - label).coerceAtLeast(1), column)
            if (tilesAdapter.maxSide != side) {
                tilesAdapter.maxSide = side
                tilesAdapter.notifyDataSetChanged()
            }
        }
    }

    private fun showCategory(category: AppCategory) {
        opened = category
        bar.visibility = View.VISIBLE
        empty.visibility = View.GONE
        list.visibility = View.VISIBLE
        title.text = root.context.getString(category.title)
        bindApps(AppCategories.grouped(visibleApps()).firstOrNull { it.first == category }?.second.orEmpty())
    }

    private fun showSearch() {
        bar.visibility = View.GONE
        val hits = allApps().filter {
            it.label.lowercase(ru).contains(query) || it.pkg.contains(query)
        }
        if (hits.isEmpty()) {
            list.visibility = View.GONE
            empty.visibility = View.VISIBLE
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
}
