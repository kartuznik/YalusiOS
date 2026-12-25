package ru.efim.padoslauncher

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Glass notification centre over the home screen. Several notifications of one app collapse into a stack
 * (a tap expands it); a tap on a card opens it, a swipe left dismisses it, «Очистить» dismisses all.
 * Rows are rebuilt from [NotifyHub] whenever it changes while the centre is open.
 */
class NotificationCenter(
    private val activity: Activity,
    private val root: View,
    private val hub: NotifyHub,
    private val icons: IconCache,
    private val resolve: (String) -> AppInfo?,
    private val onOpenItem: (NotifyHub.Item) -> Unit,
    private val onSystemShade: () -> Unit,
    private val onClosed: () -> Unit,
) {
    private class Row(val item: NotifyHub.Item, val group: List<NotifyHub.Item>, val more: Int)

    private val density = activity.resources.displayMetrics.density
    private val list: MaxHeightRecyclerView = root.findViewById(R.id.nc_list)
    private val empty: View = root.findViewById(R.id.nc_empty)
    private val emptyText: TextView = root.findViewById(R.id.nc_empty_text)
    private val allow: View = root.findViewById(R.id.nc_allow)
    private val clear: View = root.findViewById(R.id.nc_clear)
    private val adapter = Adapter()
    private val expanded = HashSet<String>()
    private val labels = HashMap<String, CharSequence>()
    private val observer: () -> Unit = ::refresh

    val isOpen: Boolean get() = root.visibility == View.VISIBLE

    init {
        root.background = GlassDrawable.panel(activity, 0f)
        root.setOnClickListener { close() }
        root.findViewById<TextView>(R.id.nc_date).text =
            SimpleDateFormat("EEEE, d MMMM", RU).format(Date()).replaceFirstChar { it.titlecase(RU) }
        list.layoutManager = LinearLayoutManager(activity)
        list.adapter = adapter
        list.itemAnimator = null
        clear.setOnClickListener {
            Haptics.tick(activity)
            hub.cancelAll()
        }
        allow.setOnClickListener {
            activity.startActivity(
                Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        root.findViewById<View>(R.id.nc_shade).apply {
            setOnClickListener { onSystemShade() }
            PressSpring.attach(this, this, PressSpring.BUTTON)
        }
        PressSpring.attach(clear, clear, PressSpring.BUTTON)
        root.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) root.post(::fitList)
        }
    }

    fun open() {
        swipe.attachToRecyclerView(list)
        hub.observe(observer)
        refresh()
        root.visibility = View.VISIBLE
        root.alpha = 0f
        list.translationY = -activity.resources.getDimension(R.dimen.overlay_slide)
        root.animate().alpha(1f).setDuration(180).setInterpolator(DECELERATE).start()
        list.animate().translationY(0f).setDuration(220).setInterpolator(DECELERATE).start()
    }

    fun close(animate: Boolean = true) {
        if (!isOpen) return
        hub.unobserve(observer)
        root.animate().cancel()
        if (!animate) {
            root.visibility = View.GONE
            onClosed()
            return
        }
        root.animate().alpha(0f).setDuration(150).withEndAction {
            root.visibility = View.GONE
            onClosed()
        }.start()
    }

    /** The list may grow down to just above the bottom inset; taps below it close the centre. */
    private fun fitList() {
        val h = root.height - root.paddingTop - root.paddingBottom
        if (h <= 0) return
        val top = activity.resources.getDimensionPixelSize(R.dimen.nc_top)
        list.maxHeightPx = (h - top - (52 + 10 + 16) * density).toInt().coerceAtLeast((160 * density).toInt())
        list.requestLayout()
    }

    private fun refresh() {
        val access = hub.connected || hub.hasAccess()
        val rows = if (access) buildRows() else emptyList()
        adapter.submit(rows)
        val none = rows.isEmpty()
        empty.visibility = if (none) View.VISIBLE else View.GONE
        emptyText.setText(if (access) R.string.nc_empty else R.string.nc_no_access)
        allow.visibility = if (access) View.GONE else View.VISIBLE
        clear.visibility = if (none) View.INVISIBLE else View.VISIBLE
    }

    private fun buildRows(): List<Row> {
        val groups = LinkedHashMap<String, MutableList<NotifyHub.Item>>()
        hub.items.forEach { groups.getOrPut(it.pkg) { ArrayList() } += it }
        val rows = ArrayList<Row>()
        groups.forEach { (pkg, items) ->
            if (items.size > 1 && pkg !in expanded) rows += Row(items[0], items, items.size - 1)
            else items.forEach { rows += Row(it, listOf(it), 0) }
        }
        return rows
    }

    private fun label(pkg: String): CharSequence = labels.getOrPut(pkg) {
        resolve(pkg)?.label ?: try {
            activity.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)) }
        } catch (e: Exception) {
            pkg
        }
    }

    private fun bindIcon(iv: ImageView, pkg: String) {
        val info = resolve(pkg)
        if (info != null) {
            icons.load(info, iv)
            return
        }
        iv.setImageDrawable(
            try {
                activity.packageManager.getApplicationIcon(pkg)
            } catch (e: Exception) {
                null
            }
        )
    }

    private fun timeText(t: Long): CharSequence {
        val now = System.currentTimeMillis()
        if (now - t < DateUtils.MINUTE_IN_MILLIS) return activity.getString(R.string.nc_now)
        return DateUtils.getRelativeTimeSpanString(t, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        var rows: List<Row> = emptyList()
            private set

        @SuppressLint("NotifyDataSetChanged")
        fun submit(list: List<Row>) {
            rows = list
            notifyDataSetChanged()
        }

        fun removeAt(pos: Int) {
            rows = rows.toMutableList().also { it.removeAt(pos) }
            notifyItemRemoved(pos)
        }

        override fun getItemCount() = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_notification, parent, false)
            val h = Holder(view)
            h.card.background = GlassDrawable.light(activity, CARD_RADIUS)
            GlassDrawable.clip(h.card, CARD_RADIUS)
            h.card.setOnClickListener {
                val row = rows.getOrNull(h.bindingAdapterPosition) ?: return@setOnClickListener
                if (row.more > 0) {
                    expanded += row.item.pkg
                    refresh()
                } else {
                    onOpenItem(row.item)
                }
            }
            PressSpring.attach(h.card, h.card, PressSpring.TILE)
            return h
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val row = rows[position]
            val item = row.item
            val app = label(item.pkg)
            bindIcon(h.icon, item.pkg)
            h.app.text = app
            h.time.text = timeText(item.time)
            h.title.text = item.title ?: app
            h.text.text = item.text
            h.text.visibility = if (item.text.isNullOrBlank()) View.GONE else View.VISIBLE
            h.more.visibility = if (row.more > 0) View.VISIBLE else View.GONE
            if (row.more > 0) h.more.text = activity.getString(R.string.nc_more, row.more)
        }
    }

    private class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val card: View = view.findViewById(R.id.nc_card)
        val icon: ImageView = view.findViewById(R.id.nc_icon)
        val app: TextView = view.findViewById(R.id.nc_app)
        val time: TextView = view.findViewById(R.id.nc_time)
        val title: TextView = view.findViewById(R.id.nc_title)
        val text: TextView = view.findViewById(R.id.nc_text)
        val more: TextView = view.findViewById(R.id.nc_more)
    }

    /** Swipe left to dismiss; the red «Убрать» field grows behind the card. Non-clearable rows don't move. */
    private val swipe = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT) {
        private val red = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = activity.getColor(R.color.badge) }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = activity.getColor(R.color.white)
            textSize = 16 * activity.resources.displayMetrics.scaledDensity
            typeface = activity.resources.getFont(R.font.inter_medium)
            textAlign = Paint.Align.CENTER
        }
        private val box = RectF()

        override fun getSwipeDirs(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int {
            val row = adapter.rows.getOrNull(vh.bindingAdapterPosition) ?: return 0
            return if (row.group.any { it.clearable }) ItemTouchHelper.LEFT else 0
        }

        override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false

        override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
            val pos = vh.bindingAdapterPosition
            val row = adapter.rows.getOrNull(pos) ?: return
            Haptics.tick(activity)
            adapter.removeAt(pos)
            hub.cancel(row.group.filter { it.clearable }.map { it.key })
        }

        override fun onChildDraw(
            c: Canvas, rv: RecyclerView, vh: RecyclerView.ViewHolder, dX: Float, dY: Float, state: Int, active: Boolean,
        ) {
            if (dX < 0) {
                val v = vh.itemView
                val card = (vh as Holder).card
                val r = CARD_RADIUS * density
                box.set(v.right + dX - r, v.top + card.top.toFloat(), v.right.toFloat(), v.top + card.bottom.toFloat())
                c.drawRoundRect(box, r, r, red)
                if (-dX > 90 * density) {
                    val cx = v.right - (-dX).coerceAtMost(150 * density) / 2
                    val cy = box.centerY() - (label.descent() + label.ascent()) / 2
                    c.drawText(activity.getString(R.string.nc_dismiss), cx, cy, label)
                }
            }
            super.onChildDraw(c, rv, vh, dX, dY, state, active)
        }
    })

    private companion object {
        const val CARD_RADIUS = 22f
        val RU = Locale("ru")
        val DECELERATE = DecelerateInterpolator()
    }
}
