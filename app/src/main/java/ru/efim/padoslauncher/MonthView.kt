package ru.efim.padoslauncher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sign

/**
 * Month grid drawn directly on a Canvas (no child views). Monday-first.
 * [rowFactor] is the row height relative to the cell width (lower = more compact).
 *
 * The header keeps the month title on the left and «‹ ›» arrows on the right. Tapping the title returns to
 * the current month, a long press on it reports [onTitleLongPress]. A day tap reports [onDayClick];
 * days with a note get a small accent dot from [hasNote].
 *
 * A sideways swipe drags the grid with the finger and the neighbour month comes in from the side; past
 * [FLIP_PART] of the width, or on a fling, it takes over. Title, arrows and weekdays stay in place.
 */
class MonthView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var rowFactor: Float = 0.85f
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    /** Months away from the current one; 0 is this month. During a move it is already the month being settled on. */
    private var monthOffset = 0

    /** How far the page of [monthOffset] is from its place, in px; the other months sit one [stride] apart. */
    private var shift = 0f
    private var settle: ValueAnimator? = null

    /** The calendar has taken the gesture: home-screen swipes are off until the finger lifts. */
    var dragging = false
        private set

    var onDayClick: ((year: Int, month: Int, day: Int) -> Unit)? = null
    var onTitleLongPress: (() -> Unit)? = null

    /** Whether the day with key `YYYY-MM-DD` has a note; drawn as a dot. */
    var hasNote: (String) -> Boolean = { false }

    private class Cell(
        val year: Int,
        val month: Int,
        val day: Int,
        val inMonth: Boolean,
        val weekend: Boolean,
        val today: Boolean,
    ) {
        val label = day.toString()
        val key = DateNotes.key(year, month + 1, day)
    }

    private class Month(val title: String, val cells: List<Cell>)

    private val ru = Locale("ru")
    private val monthFormat = SimpleDateFormat("LLLL yyyy", ru)
    private val weekdays = arrayOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")

    private val colorWhite = context.getColor(R.color.white)
    private val colorHead = context.getColor(R.color.head)
    private val colorWeekday = context.getColor(R.color.weekday)
    private val colorWeekend = context.getColor(R.color.weekend)
    private val colorMuted = context.getColor(R.color.muted)

    private val regular = resources.getFont(R.font.inter_regular)
    private val medium = resources.getFont(R.font.inter_medium)

    private val titlePaint = textPaint(sp(15f), colorWhite, medium, align = Paint.Align.LEFT)
    private val headPaint = textPaint(sp(12f), colorHead, regular)
    private val dayPaint = textPaint(sp(14f), colorWeekday, regular)
    private val todayFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = colorWhite
        alpha = 0xCC
    }
    private val chevronPath = Path()

    private val titleH get() = dp(26f)
    private val headH get() = dp(20f)
    private val maxRowH get() = dp(56f)

    /** Page width plus the gap that keeps two moving grids apart. */
    private val stride get() = width + dp(PAGE_GAP)

    /** Months by offset, built once each and dropped when the day changes. */
    private val months = HashMap<Int, Month>()
    private var monthsDay = 0

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var velocity: VelocityTracker? = null
    private var pointer = 0
    private var downX = 0f
    private var downY = 0f
    private var dragFromX = 0f
    private var shiftFrom = 0f
    /** The finger came down on a moving grid: it is not a tap on a date. */
    private var downInMotion = false

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            handleTap(e.x, e.y)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (e.y < titleH && zoneOf(e.x) == Zone.TITLE) onTitleLongPress?.invoke()
        }
    })

    private enum class Zone { TITLE, PREV, NEXT }

    /** Arrow centres sit 12 dp and 40 dp in from the right edge; each zone is 28 dp wide. */
    private fun zoneOf(x: Float): Zone = when {
        x >= width - dp(26f) -> Zone.NEXT
        x >= width - dp(54f) -> Zone.PREV
        else -> Zone.TITLE
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = titleH + headH + 6 * rowHeight(w) + dp(4f)
        setMeasuredDimension(w, h.toInt())
    }

    /**
     * Nothing is claimed on ACTION_DOWN: vertical swipes over the calendar still belong to the home screen.
     * The gesture becomes a month swipe once it is clearly more horizontal than vertical.
     */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val tracker = velocity ?: VelocityTracker.obtain().also { velocity = it }
        tracker.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointer = event.getPointerId(0)
                downX = event.x
                downY = event.y
                downInMotion = settle != null
            }
            MotionEvent.ACTION_MOVE -> {
                val i = event.findPointerIndex(pointer)
                if (i >= 0) {
                    if (!dragging) startDrag(event, event.getX(i), event.getY(i))
                    if (dragging) dragTo(event.getX(i))
                }
            }
            MotionEvent.ACTION_POINTER_UP ->
                if (dragging && event.getPointerId(event.actionIndex) == pointer) endDrag(event.getX(event.actionIndex))
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    val i = event.findPointerIndex(pointer)
                    endDrag(if (i >= 0) event.getX(i) else event.x)
                    releaseTracker()
                    return true
                }
                releaseTracker()
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    settle()
                }
                releaseTracker()
            }
        }
        return if (dragging) true else gestures.onTouchEvent(event)
    }

    private fun releaseTracker() {
        velocity?.recycle()
        velocity = null
    }

    private fun startDrag(event: MotionEvent, x: Float, y: Float) {
        val dx = x - downX
        if (abs(dx) <= slop || abs(dx) <= abs(y - downY) * AXIS_RATIO) return
        // The press is over for the tap detector, or it would still report a tap or a long press.
        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
        gestures.onTouchEvent(cancel)
        cancel.recycle()
        settle?.cancel()
        dragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
        // Counted from the edge of the slop, so the grid doesn't jump when it starts to move.
        dragFromX = downX + slop * sign(dx)
        shiftFrom = shift
    }

    private fun dragTo(x: Float) {
        shift = shiftFrom + (x - dragFromX).coerceIn(-stride, stride)
        invalidate()
    }

    private fun endDrag(x: Float) {
        dragging = false
        val moved = x - dragFromX
        val speed = velocity?.run {
            computeCurrentVelocity(1000)
            getXVelocity(pointer)
        } ?: 0f
        val fling = abs(speed) > dp(FLING_DP) && sign(speed) == sign(moved)
        // A quick flick back at the end of a long drag means «stay».
        val back = abs(speed) > dp(FLING_DP) && sign(speed) != sign(moved)
        if (fling || (abs(moved) > width * FLIP_PART && !back)) flip(if (moved < 0) 1 else -1) else settle()
    }

    /** The neighbour becomes the shown month right away; [shift] keeps it where it is on screen and runs to zero. */
    private fun flip(months: Int) {
        monthOffset += months
        shift += months * stride
        settle()
    }

    private fun settle() {
        settle?.cancel()
        if (shift == 0f) {
            invalidate()
            return
        }
        settle = ValueAnimator.ofFloat(shift, 0f).apply {
            duration = SETTLE_MS
            interpolator = SETTLE
            addUpdateListener {
                shift = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (settle === animation) settle = null
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        settle?.cancel()
        releaseTracker()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val cellW = w / 7f
        val step = stride

        // The title belongs to the month that covers more than half of the width.
        val titled = monthOffset - Math.round(shift / step)
        drawCentered(canvas, month(titled).title, 0f, titleH / 2, titlePaint)
        drawArrows(canvas, w.toFloat())

        for (i in 0..6) {
            drawCentered(canvas, weekdays[i], i * cellW + cellW / 2, titleH + headH / 2, headPaint)
        }

        if (shift == 0f) {
            drawGrid(canvas, month(monthOffset), 0f)
            return
        }
        canvas.save()
        canvas.clipRect(0f, titleH + headH, w.toFloat(), height.toFloat())
        // Pages with x = shift + page * step inside (-w, w).
        val first = floor((-w - shift) / step).toInt() + 1
        val last = ceil((w - shift) / step).toInt() - 1
        for (page in first..last) drawGrid(canvas, month(monthOffset + page), shift + page * step)
        canvas.restore()
    }

    private fun drawGrid(canvas: Canvas, month: Month, left: Float) {
        val cellW = width / 7f
        val rowH = rowHeight(width)
        month.cells.forEachIndexed { idx, cell ->
            val row = idx / 7
            val col = idx % 7
            val cx = left + col * cellW + cellW / 2
            if (cx < -cellW || cx > width + cellW) return@forEachIndexed
            val cy = titleH + headH + row * rowH + rowH / 2
            if (cell.today) {
                todayFill.color = Accent.color
                canvas.drawCircle(cx, cy, min(cellW, rowH) * 0.40f, todayFill)
                dayPaint.color = colorWhite
                dayPaint.typeface = medium
            } else {
                dayPaint.typeface = regular
                dayPaint.color = when {
                    !cell.inMonth -> colorMuted
                    cell.weekend -> colorWeekend
                    else -> colorWeekday
                }
            }
            drawCentered(canvas, cell.label, cx, cy, dayPaint)
            if (hasNote(cell.key)) {
                dotPaint.color = if (cell.today) colorWhite else Accent.color
                canvas.drawCircle(cx, cy + dp(9.5f), dp(1.75f), dotPaint)
            }
        }
    }

    private fun drawArrows(canvas: Canvas, w: Float) {
        val cy = titleH / 2
        drawChevron(canvas, w - dp(40f), cy, forward = false)
        drawChevron(canvas, w - dp(12f), cy, forward = true)
    }

    private fun drawChevron(canvas: Canvas, cx: Float, cy: Float, forward: Boolean) {
        val hw = dp(3f)
        val hh = dp(5f)
        chevronPath.reset()
        if (forward) {
            chevronPath.moveTo(cx - hw, cy - hh)
            chevronPath.lineTo(cx + hw, cy)
            chevronPath.lineTo(cx - hw, cy + hh)
        } else {
            chevronPath.moveTo(cx + hw, cy - hh)
            chevronPath.lineTo(cx - hw, cy)
            chevronPath.lineTo(cx + hw, cy + hh)
        }
        canvas.drawPath(chevronPath, chevronPaint)
    }

    private fun handleTap(x: Float, y: Float) {
        if (y < titleH) {
            when (zoneOf(x)) {
                Zone.NEXT -> flip(1)
                Zone.PREV -> flip(-1)
                Zone.TITLE -> resetToCurrent()
            }
            return
        }
        if (downInMotion) return
        val w = width
        val top = titleH + headH
        if (y < top) return
        val row = ((y - top) / rowHeight(w)).toInt()
        if (row !in 0..5) return
        val col = (x / (w / 7f)).toInt().coerceIn(0, 6)
        val cell = month(monthOffset).cells[row * 7 + col]
        onDayClick?.invoke(cell.year, cell.month + 1, cell.day)
    }

    /** Resets the view to the current month; called when the launcher comes back to the front. */
    fun resetToCurrent() {
        settle?.cancel()
        dragging = false
        monthOffset = 0
        shift = 0f
        invalidate()
    }

    private fun rowHeight(width: Int) = min((width / 7f) * rowFactor, maxRowH)

    private fun month(offset: Int): Month {
        val now = Calendar.getInstance(ru)
        val day = now.get(Calendar.YEAR) * 1000 + now.get(Calendar.DAY_OF_YEAR)
        if (day != monthsDay || months.size > MONTHS_KEPT) {
            monthsDay = day
            months.clear()
        }
        return months.getOrPut(offset) {
            val first = (now.clone() as Calendar).apply {
                set(Calendar.DAY_OF_MONTH, 1)
                add(Calendar.MONTH, offset)
            }
            Month(monthFormat.format(first.time).replaceFirstChar { it.titlecase(ru) }, buildCells(first, now))
        }
    }

    private fun buildCells(shown: Calendar, now: Calendar): List<Cell> {
        val start = shown.clone() as Calendar
        start.add(Calendar.DAY_OF_MONTH, -mondayIndex(start))

        val count = 42
        val shownMonth = shown.get(Calendar.MONTH)
        val shownYear = shown.get(Calendar.YEAR)
        val todayYear = now.get(Calendar.YEAR)
        val todayDay = now.get(Calendar.DAY_OF_YEAR)
        val c = start.clone() as Calendar
        return List(count) {
            val dow = c.get(Calendar.DAY_OF_WEEK)
            val cell = Cell(
                year = c.get(Calendar.YEAR),
                month = c.get(Calendar.MONTH),
                day = c.get(Calendar.DAY_OF_MONTH),
                inMonth = c.get(Calendar.MONTH) == shownMonth && c.get(Calendar.YEAR) == shownYear,
                weekend = dow == Calendar.SATURDAY || dow == Calendar.SUNDAY,
                today = c.get(Calendar.YEAR) == todayYear && c.get(Calendar.DAY_OF_YEAR) == todayDay,
            )
            c.add(Calendar.DAY_OF_MONTH, 1)
            cell
        }
    }

    /** Monday = 0 … Sunday = 6. */
    private fun mondayIndex(c: Calendar) = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7

    private fun drawCentered(canvas: Canvas, text: String, x: Float, cy: Float, paint: Paint) {
        val fm = paint.fontMetrics
        canvas.drawText(text, x, cy - (fm.ascent + fm.descent) / 2, paint)
    }

    private fun textPaint(size: Float, color: Int, face: Typeface, align: Paint.Align = Paint.Align.CENTER) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            textAlign = align
            typeface = face
            fontFeatureSettings = "tnum"
        }

    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private companion object {
        const val SETTLE_MS = 240L
        const val PAGE_GAP = 14f
        /** Part of the width after which a released month flips. */
        const val FLIP_PART = 0.25f
        const val FLING_DP = 450f
        /** How much more horizontal than vertical a move has to be. */
        const val AXIS_RATIO = 1.5f
        const val MONTHS_KEPT = 12
        val SETTLE = DecelerateInterpolator(1.6f)
    }
}
