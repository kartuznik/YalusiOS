package ru.efim.padoslauncher

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Looper
import android.os.MessageQueue
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.doOnNextLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Glass notification centre over the home screen. Several notifications of one app collapse into a stack:
 * a tap slides it open under a line with the app name and «Свернуть». A tap on a card opens it, a swipe left
 * dismisses it, «Очистить» dismisses all. The open groups live as long as this object: closing resets them.
 *
 * Rows follow [NotifyHub] through DiffUtil, so only what changed is touched. An update that comes while a finger
 * is on the list, a card is being swiped or rows are moving waits until that is over ([busy]).
 *
 * A group opens and closes by [GroupMotion]; a tap while it moves turns it back at once. The cards it needs are
 * made in idle time and filled when a finger touches the stack ([prepare]), so the first frame of the move is light.
 */
class NotificationCenter(
    private val activity: Activity,
    private val root: View,
    private val hub: NotifyHub,
    private val icons: IconCache,
    private val resolve: (String) -> AppInfo?,
    private val onOpenItem: (NotifyHub.Item) -> Unit,
    private val onSystemShade: () -> Unit,
    /** The centre has fully covered the home screen, or is about to uncover it. */
    private val onCovered: (Boolean) -> Unit,
    private val onClosed: () -> Unit,
) {
    /** Lock screen: the same cards, without the centre header and without the empty-state text. */
    var embedded: Boolean = false
    private val density = activity.resources.displayMetrics.density
    private val list: MaxHeightRecyclerView = root.findViewById(R.id.nc_list)
    private val empty: View = root.findViewById(R.id.nc_empty)
    private val emptyText: TextView = root.findViewById(R.id.nc_empty_text)
    private val allow: View = root.findViewById(R.id.nc_allow)
    private val clear: View = root.findViewById(R.id.nc_clear)
    private val adapter = Adapter()
    private val rowsLayout = RowsLayout()
    private val animator = GroupAnimator(::leadView) { list.post(::settled) }
    private val expanded = HashSet<String>()
    /** Swiped away here, but maybe still in the hub: the listener reports the removal a moment later. */
    private val dismissed = ArrayList<NotifyHub.Item>()
    /** From a change of rows until they have come to rest. */
    private var moving = false
    /** The group that is opening or closing now. */
    private var group: GroupMotion? = null
    private var swiped: RecyclerView.ViewHolder? = null
    private var refreshPending = false
    private var afterMove: (() -> Unit)? = null
    private val labels = HashMap<String, CharSequence>()
    /** Icons of packages that are not in the app list. */
    private val otherIcons = HashMap<String, Drawable.ConstantState?>()
    private val observer: () -> Unit = ::refresh

    val isOpen: Boolean get() = root.visibility == View.VISIBLE

    init {
        if (!embedded) root.setOnClickListener { close() }
        if (!embedded) root.findViewById<TextView>(R.id.nc_date).text =
            SimpleDateFormat("EEEE, d MMMM", RU).format(Date()).replaceFirstChar { it.titlecase(RU) }
        list.layoutManager = rowsLayout
        list.adapter = adapter
        list.itemAnimator = animator
        list.recycledViewPool.setMaxRecycledViews(TYPE_CARD, MAX_SPARE)
        // Rows are clipped by the list itself, not by their own bounds (see NotifyCardView).
        list.clipChildren = false
        list.onTouchEnd = { list.post(::flush) }
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, state: Int) {
                if (state == RecyclerView.SCROLL_STATE_IDLE) list.post(::flush)
            }
        })
        fitColumn()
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
        if (embedded) {
            root.setOnClickListener(null)
            root.isClickable = false
        }
        refresh()
        if (embedded) {
            root.visibility = View.VISIBLE
            fitList()
            return
        }
        root.visibility = View.VISIBLE
        root.alpha = 0f
        list.translationY = -activity.resources.getDimension(R.dimen.overlay_slide)
        root.animate().alpha(1f).setDuration(180).setInterpolator(DECELERATE).withEndAction { onCovered(true) }.start()
        list.animate().translationY(0f).setDuration(220).setInterpolator(DECELERATE).withEndAction(::makeSpare).start()
    }

    fun fitEmbedded() {
        if (embedded) fitList()
    }

    /** Пока экран погашен, встроенный список не слушает уведомления. Уже показанные строки остаются. */
    fun holdEmbedded() {
        if (embedded) hub.unobserve(observer)
    }

    fun resumeEmbedded() {
        if (!embedded) return
        hub.observe(observer)
        refresh()
        fitList()
    }

    /** Drops the list, the hub subscription and the swipe helper. The lock screen calls this on destroy. */
    fun release() {
        hub.unobserve(observer)
        Looper.myQueue().removeIdleHandler(spareMaker)
        swipe.attachToRecyclerView(null)
        root.animate().cancel()
        list.animate().cancel()
        list.adapter = null
        adapter.rows = emptyList()
        expanded.clear()
    }

    fun close(animate: Boolean = true) {
        if (!isOpen) return
        hub.unobserve(observer)
        Looper.myQueue().removeIdleHandler(spareMaker)
        root.animate().cancel()
        onCovered(false)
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
        if (embedded) {
            val h = root.height
            if (h > 0 && list.maxHeightPx != h) list.maxHeightPx = h
            return
        }
        fitColumn()
        val h = root.height - root.paddingTop - root.paddingBottom
        if (h <= 0) return
        val top = activity.resources.getDimensionPixelSize(R.dimen.nc_top)
        list.maxHeightPx = (h - top - (52 + 10 + 16) * density).toInt().coerceAtLeast((160 * density).toInt())
        list.requestLayout()
    }

    /**
     * Landscape: the clock and the date stay on the left, so the centred column gives way to the longest date
     * there can be. Measured over all dates, so the width is the same every day.
     */
    private fun fitColumn() {
        val res = activity.resources
        if (res.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE) return
        val date: TextView = root.findViewById(R.id.nc_date)
        val clock: TextView = root.findViewById(R.id.nc_clock)
        val left = res.getDimension(R.dimen.side_margin) +
            max(3 * density + longestDate(date.paint), clock.paint.measureText("00:00"))
        val total = (if (root.width > 0) root.width else activity.window.decorView.width) - root.paddingLeft - root.paddingRight
        if (total <= 0) return
        val free = (total - 2 * (left + res.getDimension(R.dimen.nc_date_gap))).toInt()
        val column: View = root.findViewById(R.id.nc_column)
        val width = min(res.getDimensionPixelSize(R.dimen.nc_width), free)
        if (column.layoutParams.width != width) column.layoutParams = column.layoutParams.apply { this.width = width }
    }

    private fun longestDate(paint: Paint): Float {
        val day = Calendar.getInstance(RU).apply { clear(); set(2024, Calendar.JANUARY, 1) }
        val weekday = SimpleDateFormat("EEEE, ", RU)
        val date = SimpleDateFormat("d MMMM", RU)
        var widestWeekday = 0f
        var widestDate = 0f
        repeat(7) {
            widestWeekday = max(widestWeekday, paint.measureText(weekday.format(day.time).replaceFirstChar { it.titlecase(RU) }))
            day.add(Calendar.DAY_OF_MONTH, 1)
        }
        // The month in its genitive form comes only with a day; the widest day number is found on its own.
        val widestDay = (10..31).maxOf { paint.measureText(it.toString()) }
        for (m in Calendar.JANUARY..Calendar.DECEMBER) {
            day.set(2024, m, 1)
            widestDate = max(widestDate, paint.measureText(date.format(day.time).substring(1)) + widestDay)
        }
        return widestWeekday + widestDate
    }

    private fun busy() = moving || swiped != null || list.touching || list.scrollState != RecyclerView.SCROLL_STATE_IDLE

    /** The hub changed. */
    private fun refresh() {
        if (busy()) refreshPending = true else submit()
    }

    private fun flush() {
        if (!moving && swiped == null) afterMove?.let {
            afterMove = null
            it()
        }
        if (refreshPending && isOpen) refresh()
    }

    /** Shows the hub's current rows; the ones that changed move or fade to their new state. */
    private fun submit() {
        refreshPending = false
        val old = adapter.rows
        val rows = if (hasAccess()) buildRows() else emptyList()
        if (rows == old) {
            if (!moving) showState()
            return
        }
        val atTop = !list.canScrollVertically(-1)
        val diff = DiffUtil.calculateDiff(NotifyRow.Diff(old, rows), true)
        moving = true
        // The list keeps its height until the rows have settled; a shorter one would cut them off on their way.
        list.holdHeightPx = list.height
        adapter.rows = rows
        diff.dispatchUpdatesTo(adapter)
        if (atTop && rows.isNotEmpty()) rowsLayout.scrollToPositionWithOffset(0, 0)
        if (rows.isNotEmpty()) showState()
        list.doOnNextLayout { if (!animator.isRunning) list.post(::settled) }
    }

    /** Opens the stack in place: its line appears where the top card was. */
    private fun open(pkg: String) {
        val rows = adapter.rows
        val at = rows.indexOfFirst { it is NotifyRow.Card && it.pkg == pkg && it.more > 0 }
        val stack = rows.getOrNull(at) as? NotifyRow.Card ?: return
        val view = list.findViewHolderForAdapterPosition(at)?.itemView as? NotifyCardView ?: return
        view.card.animate().cancel()
        val top = view.top
        val (cards, height) = prepare(stack, view)
        rowsLayout.extraEnd = height - view.height + max(0, -top) + 1
        val before = rows.subList(0, at).toList()
        val after = rows.subList(at + 1, rows.size).toList()
        val open = openRows(stack.group)
        adapter.rows = before + open.take(1 + cards) + after
        adapter.notifyItemChanged(at, Unit)
        adapter.notifyItemInserted(at)
        if (cards > 1) adapter.notifyItemRangeInserted(at + 2, cards - 1)
        rowsLayout.scrollToPositionWithOffset(at, max(0, top))
        start(GroupMotion(list, pkg, at, cards, stack.more, true, top, view.card.scaleX) { finish(it, at, cards, before, open, after) })
    }

    /** Closes the group in place, the same way back. */
    private fun fold(pkg: String) {
        val rows = adapter.rows
        val at = rows.indexOfFirst { it is NotifyRow.Header && it.pkg == pkg }
        val line = list.findViewHolderForAdapterPosition(at)?.itemView ?: return
        val open = listOf(rows[at]) + rows.drop(at + 1).takeWhile { it is NotifyRow.Card && it.pkg == pkg }
        val size = open.size - 1
        val lead = list.findViewHolderForAdapterPosition(at + 1)?.itemView as? NotifyCardView
        // Cards of a long group below the edge of the list stay out of the move.
        var cards = 1
        var bottom = lead?.bottom ?: 0
        while (cards < size) {
            val v = list.findViewHolderForAdapterPosition(at + 1 + cards)?.itemView ?: break
            if (v.top >= list.height) break
            bottom = v.bottom
            cards++
        }
        val before = rows.subList(0, at).toList()
        val after = rows.subList(at + open.size, rows.size).toList()
        val stackHeight = lead?.stackLook(size - 1)?.rowHeight ?: 0
        val growth = if (lead == null) list.height else bottom - line.top - stackHeight
        rowsLayout.extraEnd = growth + 1
        // Near the end of a scrolled list the rows above come down.
        if (list.canScrollVertically(-1) && line.top + stackHeight + after.size * MIN_ROW * density < list.height) {
            rowsLayout.extraStart = growth + 1
        }
        if (cards < size) {
            adapter.rows = before + open.take(1 + cards) + after
            adapter.notifyItemRangeRemoved(at + 1 + cards, size - cards)
        }
        rowsLayout.scrollToPositionWithOffset(at, line.top)
        start(GroupMotion(list, pkg, at, cards, size - 1, false, null, 1f) { finish(it, at, cards, before, open, after) })
    }

    private fun start(motion: GroupMotion) {
        moving = true
        group = motion
        // The rows are placed by the motion alone.
        list.itemAnimator = null
    }

    /** The group has come to rest: [cards] of its cards are in the list, the rest are added or all are put together. */
    private fun finish(
        isOpen: Boolean, at: Int, cards: Int, before: List<NotifyRow>, open: List<NotifyRow>, after: List<NotifyRow>,
    ) {
        val motion = group ?: return
        group = null
        rowsLayout.extraStart = 0
        rowsLayout.extraEnd = 0
        val size = open.size - 1
        if (isOpen) {
            expanded += motion.pkg
            if (cards < size) {
                adapter.rows = before + open + after
                adapter.notifyItemRangeInserted(at + 1 + cards, size - cards)
            }
        } else {
            expanded -= motion.pkg
            val items = open.drop(1).map { (it as NotifyRow.Card).item }
            adapter.rows = before + NotifyRow.Card(items[0], items, 0) + after
            if (cards > 1) adapter.notifyItemRangeRemoved(at + 2, cards - 1)
            adapter.notifyItemRemoved(at)
            adapter.notifyItemChanged(at, Unit)
            rowsLayout.scrollToPositionWithOffset(at, motion.closedTop)
        }
        list.post(::settled)
    }

    /** A tap on a stack or on «Свернуть»; [card] is the tapped card. */
    private fun toggle(pkg: String, open: Boolean, card: View?) {
        val motion = group
        when {
            motion != null && motion.pkg == pkg -> motion.reverse(card)
            // Rows are still moving after an update.
            moving || swiped != null -> afterMove = { toggle(pkg, open, null) }
            open -> open(pkg)
            else -> fold(pkg)
        }
    }

    private fun settled() {
        if (!moving || group != null || animator.isRunning) return
        if (list.isLayoutRequested) {
            list.doOnNextLayout { list.post(::settled) }
            return
        }
        moving = false
        if (list.itemAnimator == null) list.itemAnimator = animator
        list.holdHeightPx = 0
        showState()
        flush()
        makeSpare()
    }

    /**
     * Fills spare cards with the cards of [stack] that will be seen under [view], and measures them. They go back to
     * the pool, from where the list takes them when the group opens. Returns how many cards of the group fit on the
     * list, with the top one, and the height of the open group with that many.
     */
    private fun prepare(stack: NotifyRow.Card, view: NotifyCardView): Pair<Int, Int> {
        val pool = list.recycledViewPool
        val line = (pool.getRecycledView(TYPE_HEADER) ?: adapter.createViewHolder(list, TYPE_HEADER)) as HeaderHolder
        adapter.bindHeader(line, stack.pkg)
        layOut(line.itemView)
        pool.putRecycledView(line)
        val look = view.stackLook(stack.more)
        // The top card without «Ещё N» and the edges.
        var height = line.itemView.height + view.height - (look.rowHeight - view.plainRowHeight)
        val taken = ArrayList<CardHolder>()
        while (taken.size < stack.more && max(0, view.top) + height < list.maxHeightPx) {
            val i = taken.size + 1
            val h = (pool.getRecycledView(TYPE_CARD) ?: adapter.createViewHolder(list, TYPE_CARD)) as CardHolder
            val item = stack.group[i]
            h.row = NotifyRow.Card(item, listOf(item), i)
            adapter.bindCard(h, h.row as NotifyRow.Card)
            layOut(h.itemView)
            h.card.background.setBounds(0, 0, h.card.width, h.card.height)
            height += h.itemView.height
            taken += h
        }
        // The pool gives back the last one first.
        taken.asReversed().forEach(pool::putRecycledView)
        return taken.size + 1 to height
    }

    /** With the same sizes the list will use, so it doesn't measure the row again. */
    private fun layOut(row: View) {
        val lp = row.layoutParams
        row.measure(
            View.MeasureSpec.makeMeasureSpec(list.width, View.MeasureSpec.EXACTLY),
            if (lp.height > 0) View.MeasureSpec.makeMeasureSpec(lp.height, View.MeasureSpec.EXACTLY)
            else View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)
    }

    /** Makes the cards the next opening or closing needs, one at a time while nothing else is going on. */
    private fun makeSpare() {
        if (!isOpen) return
        Looper.myQueue().removeIdleHandler(spareMaker)
        Looper.myQueue().addIdleHandler(spareMaker)
    }

    private val spareMaker = MessageQueue.IdleHandler {
        if (!isOpen) return@IdleHandler false
        if (busy()) return@IdleHandler true
        val pool = list.recycledViewPool
        val rows = adapter.rows
        val fit = (list.maxHeightPx / (TYPICAL_ROW * density)).roundToInt()
        val last = if (list.childCount == 0) -1 else list.getChildAdapterPosition(list.getChildAt(list.childCount - 1))
        var cards = 0
        var line = 0
        for (row in rows) {
            if (row is NotifyRow.Card && row.more > 0) {
                cards = max(cards, min(row.more, fit - 1))
                line = 1
            } else if (row is NotifyRow.Header) {
                // Rows that come up from below when the group closes.
                cards = max(cards, min(rows.size - 1 - last, fit - 1))
            }
        }
        val type = when {
            pool.getRecycledViewCount(TYPE_HEADER) < line -> TYPE_HEADER
            pool.getRecycledViewCount(TYPE_CARD) < cards -> TYPE_CARD
            else -> return@IdleHandler false
        }
        pool.putRecycledView(adapter.createViewHolder(list, type))
        true
    }

    private fun hasAccess() = hub.connected || hub.hasAccess()

    private fun showState() {
        val access = hasAccess()
        val none = adapter.rows.isEmpty()
        if (embedded) {
            empty.visibility = View.GONE
            return
        }
        empty.visibility = if (none) View.VISIBLE else View.GONE
        emptyText.setText(if (access) R.string.nc_empty else R.string.nc_no_access)
        allow.visibility = if (access) View.GONE else View.VISIBLE
        clear.visibility = if (none) View.INVISIBLE else View.VISIBLE
    }

    private fun buildRows(): List<NotifyRow> {
        dismissed.retainAll(hub.items.toSet())
        val groups = LinkedHashMap<String, MutableList<NotifyHub.Item>>()
        hub.items.forEach { if (it !in dismissed) groups.getOrPut(it.pkg) { ArrayList() } += it }
        // A group down to one card is no longer a group.
        expanded.retainAll { (groups[it]?.size ?: 0) > 1 }
        val rows = ArrayList<NotifyRow>()
        groups.forEach { (pkg, items) ->
            when {
                items.size == 1 -> rows += NotifyRow.Card(items[0], items, 0)
                pkg in expanded -> rows += openRows(items)
                else -> rows += NotifyRow.Card(items[0], items, 0)
            }
        }
        return rows
    }

    /** The line of an open group and its cards. */
    private fun openRows(items: List<NotifyHub.Item>): List<NotifyRow> =
        listOf<NotifyRow>(NotifyRow.Header(items[0].pkg)) +
            items.mapIndexed { i, it -> NotifyRow.Card(it, listOf(it), i, if (i == 0) items.size - 1 else 0) }

    /** The top card of a group as it is laid out now. */
    private fun leadView(pkg: String): View? {
        val at = adapter.rows.indexOfFirst { it is NotifyRow.Card && it.pkg == pkg }
        return if (at < 0) null else list.findViewHolderForAdapterPosition(at)?.itemView
    }

    /** «5 мин. назад» moves on while the centre stays open. */
    fun refreshTimes() {
        for (i in 0 until list.childCount) {
            val h = list.getChildViewHolder(list.getChildAt(i)) as? CardHolder ?: continue
            val text = timeText((h.row as? NotifyRow.Card ?: continue).item.time)
            if (h.time.text.toString() != text.toString()) h.time.text = text
        }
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
        // A picture still on its way for the app this view showed before must not land here.
        iv.tag = null
        if (pkg !in otherIcons) {
            val icon = try {
                activity.packageManager.getApplicationIcon(pkg)
            } catch (e: Exception) {
                null
            }
            otherIcons[pkg] = icon?.constantState
            iv.setImageDrawable(icon)
            return
        }
        iv.setImageDrawable(otherIcons[pkg]?.newDrawable(activity.resources))
    }

    private fun timeText(t: Long): CharSequence {
        val now = System.currentTimeMillis()
        if (now - t < DateUtils.MINUTE_IN_MILLIS) return activity.getString(R.string.nc_now)
        return DateUtils.getRelativeTimeSpanString(t, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
    }

    /** Lays out rows beyond the edges while a group moves: they are seen on the way. The list stands still then. */
    private inner class RowsLayout : LinearLayoutManager(activity) {
        var extraStart = 0
        var extraEnd = 0

        override fun calculateExtraLayoutSpace(state: RecyclerView.State, extra: IntArray) {
            super.calculateExtraLayoutSpace(state, extra)
            extra[0] = max(extra[0], extraStart)
            extra[1] = max(extra[1], extraEnd)
        }

        override fun onLayoutCompleted(state: RecyclerView.State?) {
            super.onLayoutCompleted(state)
            group?.place()
        }

        override fun scrollVerticallyBy(dy: Int, recycler: RecyclerView.Recycler?, state: RecyclerView.State?) =
            if (group != null) 0 else super.scrollVerticallyBy(dy, recycler, state)
    }

    private inner class Adapter : RecyclerView.Adapter<NotifyHolder>() {
        var rows: List<NotifyRow> = emptyList()

        override fun getItemCount() = rows.size

        override fun getItemViewType(position: Int) = if (rows[position] is NotifyRow.Header) TYPE_HEADER else TYPE_CARD

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): NotifyHolder {
            val inflater = LayoutInflater.from(parent.context)
            if (viewType == TYPE_HEADER) {
                val h = HeaderHolder(inflater.inflate(R.layout.item_notification_group, parent, false))
                h.collapse.setOnClickListener {
                    val pkg = h.row?.pkg ?: return@setOnClickListener
                    toggle(pkg, open = false, card = null)
                }
                PressSpring.attach(h.collapse, h.collapse, PressSpring.BUTTON)
                return h
            }
            val h = CardHolder(inflater.inflate(R.layout.item_notification, parent, false))
            h.card.background = CardGlass(activity, NotifyCardView.CARD_RADIUS)
            GlassDrawable.clip(h.card, NotifyCardView.CARD_RADIUS)
            h.card.setOnClickListener {
                val row = h.row as? NotifyRow.Card ?: return@setOnClickListener
                if (row.more > 0 || group?.pkg == row.pkg) toggle(row.pkg, open = true, card = h.card) else onOpenItem(row.item)
            }
            PressSpring.attach(h.card, h.card, PressSpring.TILE, onTouch = {
                val row = h.row
                if (it.actionMasked == MotionEvent.ACTION_DOWN && !moving && row is NotifyRow.Card && row.more > 0) {
                    prepare(row, h.view)
                }
                false
            })
            return h
        }

        override fun onBindViewHolder(holder: NotifyHolder, position: Int) {
            val row = rows[position]
            holder.row = row
            when (row) {
                is NotifyRow.Header -> bindHeader(holder as HeaderHolder, row.pkg)
                is NotifyRow.Card -> bindCard(holder as CardHolder, row)
            }
        }

        override fun onViewRecycled(holder: NotifyHolder) = GroupMotion.reset(holder.itemView)

        fun bindHeader(h: HeaderHolder, pkg: String) {
            h.app.show(label(pkg))
        }

        /** Touches only what differs: a card prepared for this very notification keeps its measured text. */
        fun bindCard(h: CardHolder, row: NotifyRow.Card) {
            val item = row.item
            if (h.item !== item) {
                h.item = item
                val app = label(item.pkg)
                bindIcon(h.icon, item.pkg)
                h.app.show(app)
                h.title.text = item.title ?: app
                h.text.text = item.text
                h.text.visibility = if (item.text.isNullOrBlank()) View.GONE else View.VISIBLE
            }
            h.time.show(timeText(item.time))
            h.more.visibility = if (row.more > 0) View.VISIBLE else View.GONE
            // The top card of an open group has it too: it is seen again as the group closes.
            val under = max(row.more, row.under)
            if (under > 0) h.more.show(activity.getString(R.string.nc_more, under))
            h.view.setStack(row.more)
        }

        private fun TextView.show(value: CharSequence) {
            if (text.toString() != value.toString()) text = value
        }
    }

    private class HeaderHolder(view: View) : NotifyHolder(view) {
        val app: TextView = view.findViewById(R.id.nc_group_app)
        val collapse: View = view.findViewById(R.id.nc_collapse)
    }

    private class CardHolder(view: View) : NotifyHolder(view) {
        val view = view as NotifyCardView
        val card: View = view.findViewById(R.id.nc_card)
        val icon: ImageView = view.findViewById(R.id.nc_icon)
        val app: TextView = view.findViewById(R.id.nc_app)
        val time: TextView = view.findViewById(R.id.nc_time)
        val title: TextView = view.findViewById(R.id.nc_title)
        val text: TextView = view.findViewById(R.id.nc_text)
        val more: TextView = view.findViewById(R.id.nc_more)
        var item: NotifyHub.Item? = null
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
            val row = (vh as NotifyHolder).row as? NotifyRow.Card ?: return 0
            if (group != null) return 0
            return if (row.group.any { it.clearable }) ItemTouchHelper.LEFT else 0
        }

        override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, state: Int) {
            super.onSelectedChanged(vh, state)
            if (vh != null) swiped = vh
        }

        /** The card is back in its place, or gone. */
        override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
            super.clearView(rv, vh)
            if (swiped !== vh) return
            swiped = null
            list.post(::flush)
        }

        override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false

        override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
            val row = (vh as NotifyHolder).row as? NotifyRow.Card ?: return
            Haptics.tick(activity)
            if (swiped === vh) swiped = null
            val gone = row.group.filter { it.clearable }
            dismissed += gone
            hub.cancel(gone.map { it.key })
            val at = vh.bindingAdapterPosition
            if (gone.size < row.group.size && at >= 0) {
                // The cards that stay come back as a new row: the swiped one is already off the screen.
                adapter.rows = adapter.rows.filterIndexed { i, _ -> i != at }
                adapter.notifyItemRemoved(at)
            }
            submit()
            // If the system kept the notification after all, its card comes back.
            list.postDelayed({
                if (dismissed.removeAll(gone.toSet())) refresh()
            }, DISMISS_CHECK_MS)
        }

        override fun onChildDraw(
            c: Canvas, rv: RecyclerView, vh: RecyclerView.ViewHolder, dX: Float, dY: Float, state: Int, active: Boolean,
        ) {
            if (dX < 0) {
                val v = vh.itemView
                val card = (vh as CardHolder).card
                val r = NotifyCardView.CARD_RADIUS * density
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
        const val TYPE_CARD = 0
        const val TYPE_HEADER = 1
        const val DISMISS_CHECK_MS = 1500L
        /** Rows of cards in dp: the usual one, and the shortest possible. */
        const val TYPICAL_ROW = 120f
        const val MIN_ROW = 90f
        const val MAX_SPARE = 12
        val RU = Locale("ru")
        val DECELERATE = DecelerateInterpolator()
    }
}
