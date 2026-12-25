package ru.efim.padoslauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/** Status-bar glyphs, iOS style: filled SF-Symbols look on a 24-unit artboard, shown left of the Wi-Fi icon. */
enum class StatusIcon { SIM_ERROR, AIRPLANE, DND, SILENT, VIBRATE, ALARM, ROTATION_LOCK, HEADPHONES, BLUETOOTH, BLUETOOTH_DEVICE, VPN }

/**
 * The active status glyphs in a row, right-aligned against the Wi-Fi icon. Nothing is drawn or measured while the
 * set is empty. Shapes are plain paths, so there is no drawing cost beyond the row itself.
 */
class StatusIconsView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val unit = 13f * density / 24f
    private val gap = 6f * density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glyphs: Map<StatusIcon, Glyph> = buildGlyphs(resources.getFont(R.font.inter_medium))
    private var shown: List<StatusIcon> = emptyList()

    /** One glyph: its width in artboard units, a filled part and strokes (each with its own width). */
    private class Glyph(val units: Float, val fill: Path?, val strokes: List<Pair<Path, Float>>)

    /** Replaces the shown set; an empty set hides the view so it takes no space. */
    fun set(icons: Collection<StatusIcon>) {
        val sorted = StatusIcon.values().filter { it in icons }
        if (sorted == shown) return
        shown = sorted
        visibility = if (sorted.isEmpty()) GONE else VISIBLE
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val units = shown.sumOf { glyphs.getValue(it).units.toDouble() }.toFloat()
        val w = units * unit + gap * (shown.size - 1).coerceAtLeast(0)
        setMeasuredDimension(ceil(w.toDouble()).toInt(), (13f * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        var x = 0f
        for (icon in shown) {
            val g = glyphs.getValue(icon)
            canvas.save()
            canvas.translate(x, 0f)
            canvas.scale(unit, unit)
            g.fill?.let { canvas.drawPath(it, fill) }
            for ((path, width) in g.strokes) {
                stroke.strokeWidth = width
                canvas.drawPath(path, stroke)
            }
            canvas.restore()
            x += g.units * unit + gap
        }
    }

    private fun buildGlyphs(inter: Typeface): Map<StatusIcon, Glyph> {
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = inter
            textSize = 11.6f
        }
        // «VPN» centred on the artboard by its ink bounds, like the text in the mockup.
        val vpnText = Path().also { textPaint.getTextPath("VPN", 0, 3, 0f, 0f, it) }
        val tb = RectF().also { vpnText.computeBounds(it, true) }
        vpnText.offset(17f - tb.centerX(), 12f - tb.centerY())

        val ring = Path().apply { addOval(RectF(1.6f, 3.8f, 20.4f, 22.6f), Path.Direction.CW) }
        val legs = outline(polyline(6.2f, 19.4f, 4.6f, 21.6f), 1.8f) union outline(polyline(15.8f, 19.4f, 17.4f, 21.6f), 1.8f)
        val hands = outline(polyline(11f, 13.2f, 11f, 8.6f), 1.7f) union outline(polyline(11f, 13.2f, 14.3f, 15.1f), 1.7f)
        val ears = (oval(1.2f, 2.4f, 6.2f, 6.2f) union oval(14.6f, 2.4f, 6.2f, 6.2f)) cut outline(ring, 1.8f)
        val alarm = ((ears union legs) union oval(3.4f, 5.6f, 15.2f, 15.2f)) cut hands

        val bell = Path().apply {
            moveTo(2.8f, 17.4f)
            lineTo(5.4f, 14.6f)
            cubicTo(5.4f, 9.2f, 6.4f, 4.9f, 11f, 4.9f)
            cubicTo(15.6f, 4.9f, 16.6f, 9.2f, 16.6f, 14.6f)
            lineTo(19.2f, 17.4f)
            close()
        }
        val slashLine = polyline(2.6f, 2.4f, 19.6f, 21.2f)
        val silent = (bell union oval(9.7f, 2.4f, 2.6f, 2.6f) union oval(8.5f, 18.4f, 5f, 3f)) cut outline(slashLine, 4.4f)

        val bluetoothRune = { dx: Float -> polyline(2f + dx, 7.5f, 12f + dx, 16.5f, 7f + dx, 21.2f, 7f + dx, 2.8f, 12f + dx, 7.5f, 2f + dx, 16.5f) }
        val siren = polygon(3.6f, 2.8f, 11.2f, 2.8f, 15.2f, 6.8f, 15.2f, 21.2f, 3.6f, 21.2f)
        val simBody = ((siren union outline(siren, 1.4f)) cut rr(8.35f, 6.8f, 2.1f, 8f, 1.05f)) cut oval(8.15f, 16.4f, 2.5f, 2.5f)

        val t = 230.0 * Math.PI / 180.0
        val cx = 11f + 8.6f * cos(t).toFloat()
        val cy = 12f + 8.6f * sin(t).toFloat()
        val dx = -sin(t).toFloat()
        val dy = cos(t).toFloat()
        val nx = cos(t).toFloat()
        val ny = sin(t).toFloat()
        val arrowHead = polygon(
            cx + dx * 3f, cy + dy * 3f,
            cx - dx * 0.8f + nx * 2.7f, cy - dy * 0.8f + ny * 2.7f,
            cx - dx * 0.8f - nx * 2.7f, cy - dy * 0.8f - ny * 2.7f,
        )

        val plane = polygon(
            19.6f, 10.7f, 13.4f, 10.7f, 8.8f, 2.4f, 6.6f, 2.4f, 9.4f, 10.7f, 4.9f, 10.7f, 3.2f, 7.4f, 1.7f, 7.4f,
            2.6f, 12f, 1.7f, 16.6f, 3.2f, 16.6f, 4.9f, 13.3f, 9.4f, 13.3f, 6.6f, 21.6f, 8.8f, 21.6f, 13.4f, 13.3f, 19.6f, 13.3f,
        ) union oval(17.4f, 10.7f, 4.6f, 2.6f)

        return mapOf(
            StatusIcon.VPN to Glyph(34f, vpnText, listOf(rr(1.4f, 4.4f, 31.2f, 15.2f, 4.2f) to 1.8f)),
            StatusIcon.BLUETOOTH to Glyph(14f, null, listOf(bluetoothRune(0f) to 2.1f)),
            StatusIcon.BLUETOOTH_DEVICE to Glyph(
                26f,
                oval(0.6f, 10.3f, 3.4f, 3.4f) union oval(22f, 10.3f, 3.4f, 3.4f),
                listOf(bluetoothRune(6f) to 2.1f),
            ),
            StatusIcon.VIBRATE to Glyph(
                24f,
                rr(7.5f, 3f, 9f, 18f, 2.4f) cut rr(10.2f, 4.6f, 3.6f, 1.2f, 0.6f),
                listOf(
                    polyline(4.6f, 6.5f, 2.2f, 9.25f, 4.6f, 12f, 2.2f, 14.75f, 4.6f, 17.5f) to 1.6f,
                    polyline(19.4f, 6.5f, 21.8f, 9.25f, 19.4f, 12f, 21.8f, 14.75f, 19.4f, 17.5f) to 1.6f,
                ),
            ),
            StatusIcon.SILENT to Glyph(22f, silent, listOf(slashLine to 1.9f)),
            StatusIcon.DND to Glyph(20f, oval(1.4f, 3.4f, 17.2f, 17.2f) cut oval(6.6f, -0.6f, 15.6f, 15.6f), emptyList()),
            StatusIcon.ALARM to Glyph(22f, alarm, emptyList()),
            StatusIcon.AIRPLANE to Glyph(22f, plane, emptyList()),
            StatusIcon.HEADPHONES to Glyph(
                22f,
                rr(1.4f, 12.6f, 5.6f, 8.8f, 2.2f) union rr(15f, 12.6f, 5.6f, 8.8f, 2.2f),
                listOf(
                    arc(2.6f, 4.4f, 16.8f, 16.8f, 180f, 180f) to 2f,
                    polyline(2.6f, 12.8f, 2.6f, 15f) to 2f,
                    polyline(19.4f, 12.8f, 19.4f, 15f) to 2f,
                ),
            ),
            StatusIcon.ROTATION_LOCK to Glyph(
                22f,
                arrowHead union rr(7.3f, 11.2f, 7.4f, 5.9f, 1.4f),
                listOf(
                    arc(2.4f, 3.4f, 17.2f, 17.2f, -60f, 290f) to 1.9f,
                    arc(8.9f, 7.7f, 4.2f, 5.2f, 180f, 180f) to 1.5f,
                    polyline(8.9f, 10.3f, 8.9f, 11.6f) to 1.5f,
                    polyline(13.1f, 10.3f, 13.1f, 11.6f) to 1.5f,
                ),
            ),
            StatusIcon.SIM_ERROR to Glyph(18f, simBody, emptyList()),
        )
    }

    private companion object {
        fun rr(x: Float, y: Float, w: Float, h: Float, r: Float): Path =
            Path().apply { addRoundRect(RectF(x, y, x + w, y + h), r, r, Path.Direction.CW) }

        fun oval(x: Float, y: Float, w: Float, h: Float): Path =
            Path().apply { addOval(RectF(x, y, x + w, y + h), Path.Direction.CW) }

        fun arc(x: Float, y: Float, w: Float, h: Float, start: Float, sweep: Float): Path =
            Path().apply { addArc(RectF(x, y, x + w, y + h), start, sweep) }

        /** Open polyline through the points (x0, y0, x1, y1 …). */
        fun polyline(vararg p: Float): Path {
            val path = Path()
            path.moveTo(p[0], p[1])
            var i = 2
            while (i < p.size) {
                path.lineTo(p[i], p[i + 1])
                i += 2
            }
            return path
        }

        fun polygon(vararg p: Float): Path = polyline(*p).apply { close() }

        /** The area a stroke covers, so a stroke can be cut out of a filled shape. */
        fun outline(path: Path, width: Float): Path {
            val paint = Paint().apply {
                style = Paint.Style.STROKE
                strokeWidth = width
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            return Path().also { paint.getFillPath(path, it) }
        }

        infix fun Path.union(other: Path): Path = Path(this).apply { op(other, Path.Op.UNION) }

        infix fun Path.cut(other: Path): Path = Path(this).apply { op(other, Path.Op.DIFFERENCE) }
    }
}
