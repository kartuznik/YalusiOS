package ru.efim.padoslauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.min

/**
 * Month grid drawn directly on a Canvas (no child views). Monday-first.
 * [rowFactor] is the row height relative to the cell width (lower = more compact).
 *
 * The header keeps the month title on the left and «‹ ›» arrows on the right. Tapping the title returns to
 * the current month, a long press on it reports [onTitleLongPress]. A day tap reports [onDayClick];
 * days with a note get a small accent dot from [hasNote].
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

    /** Months away from the current one; 0 is this month. */
    var monthOffset: Int = 0
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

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
    )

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

    override fun onTouchEvent(event: MotionEvent): Boolean = gestures.onTouchEvent(event)

    override fun onDraw(canvas: Canvas) {
        val w = width
        val cellW = w / 7f
        val rowH = rowHeight(w)
        val now = Calendar.getInstance(ru)
        val shown = shownMonth(now)

        val title = monthFormat.format(shown.time).replaceFirstChar { it.titlecase(ru) }
        drawCentered(canvas, title, 0f, titleH / 2, titlePaint)
        drawArrows(canvas, w.toFloat())

        for (i in 0..6) {
            drawCentered(canvas, weekdays[i], i * cellW + cellW / 2, titleH + headH / 2, headPaint)
        }

        buildCells(shown, now).forEachIndexed { idx, cell ->
            val row = idx / 7
            val col = idx % 7
            val cx = col * cellW + cellW / 2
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
            drawCentered(canvas, cell.day.toString(), cx, cy, dayPaint)
            if (hasNote(DateNotes.key(cell.year, cell.month + 1, cell.day))) {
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
                Zone.NEXT -> monthOffset += 1
                Zone.PREV -> monthOffset -= 1
                Zone.TITLE -> monthOffset = 0
            }
            return
        }
        val w = width
        val top = titleH + headH
        if (y < top) return
        val row = ((y - top) / rowHeight(w)).toInt()
        if (row !in 0..5) return
        val col = (x / (w / 7f)).toInt().coerceIn(0, 6)
        val now = Calendar.getInstance(ru)
        val cell = buildCells(shownMonth(now), now)[row * 7 + col]
        onDayClick?.invoke(cell.year, cell.month + 1, cell.day)
    }

    /** Resets the view to the current month; called when the launcher comes back to the front. */
    fun resetToCurrent() {
        monthOffset = 0
    }

    private fun rowHeight(width: Int) = min((width / 7f) * rowFactor, maxRowH)

    private fun shownMonth(now: Calendar): Calendar = (now.clone() as Calendar).apply {
        set(Calendar.DAY_OF_MONTH, 1)
        add(Calendar.MONTH, monthOffset)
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
}
