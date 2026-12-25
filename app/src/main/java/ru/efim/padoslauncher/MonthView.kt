package ru.efim.padoslauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.min

/**
 * Month grid drawn directly on a Canvas (no child views). Monday-first.
 * [rowFactor] is the row height relative to the cell width (lower = more compact).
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

    private class Cell(val day: Int, val inMonth: Boolean, val weekend: Boolean, val today: Boolean)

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

    private val titleH get() = dp(26f)
    private val headH get() = dp(20f)
    private val maxRowH get() = dp(56f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = titleH + headH + 6 * rowHeight(w) + dp(4f)
        setMeasuredDimension(w, h.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val cellW = w / 7f
        val rowH = rowHeight(w)
        val now = Calendar.getInstance(ru)

        val title = monthFormat.format(now.time).replaceFirstChar { it.titlecase(ru) }
        drawCentered(canvas, title, 0f, titleH / 2, titlePaint)

        for (i in 0..6) {
            drawCentered(canvas, weekdays[i], i * cellW + cellW / 2, titleH + headH / 2, headPaint)
        }

        buildCells(now).forEachIndexed { idx, cell ->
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
        }
    }

    private fun rowHeight(width: Int) = min((width / 7f) * rowFactor, maxRowH)

    private fun buildCells(now: Calendar): List<Cell> {
        val start = now.clone() as Calendar
        start.set(Calendar.DAY_OF_MONTH, 1)
        start.add(Calendar.DAY_OF_MONTH, -mondayIndex(start))

        val count = 42
        val currentMonth = now.get(Calendar.MONTH)
        val todayYear = now.get(Calendar.YEAR)
        val todayDay = now.get(Calendar.DAY_OF_YEAR)
        val c = start.clone() as Calendar
        return List(count) {
            val dow = c.get(Calendar.DAY_OF_WEEK)
            val cell = Cell(
                day = c.get(Calendar.DAY_OF_MONTH),
                inMonth = c.get(Calendar.MONTH) == currentMonth,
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
