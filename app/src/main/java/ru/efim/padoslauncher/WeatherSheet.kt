package ru.efim.padoslauncher

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Forecast sheet behind the weather pill: now, 24 hours and 5 days. Opens with the cached answer at once
 * and refreshes in the background when it is older than the TTL (or when «обновлено» is tapped).
 */
class WeatherSheet(
    private val activity: Activity,
    private val root: View,
    private val repo: WeatherRepo,
    private val onUpdated: (Weather) -> Unit,
    private val onClosed: () -> Unit,
) {
    private val ru = Locale("ru")
    private val panel: View = root.findViewById(R.id.weather_panel)
    private val hours: LinearLayout = root.findViewById(R.id.weather_hours)
    private val days: LinearLayout = root.findViewById(R.id.weather_days)
    private val updated: TextView = root.findViewById(R.id.weather_updated)
    private val density = activity.resources.displayMetrics.density
    private val decelerate = DecelerateInterpolator()
    private val medium = activity.resources.getFont(R.font.inter_medium)

    val isOpen: Boolean get() = root.visibility == View.VISIBLE

    init {
        panel.background = GlassDrawable.panel(activity, 34f)
        GlassDrawable.clip(panel, 34f)
        root.setOnClickListener { close() }
        val done = root.findViewById<TextView>(R.id.weather_done)
        Accent.links(done)
        done.setOnClickListener { close() }
        updated.setOnClickListener { refresh(force = true) }
    }

    fun open() {
        root.visibility = View.VISIBLE
        root.alpha = 0f
        panel.translationY = activity.resources.getDimension(R.dimen.overlay_slide)
        root.animate().alpha(1f).setDuration(180).setInterpolator(decelerate).start()
        panel.animate().translationY(0f).setDuration(220).setInterpolator(decelerate).start()
        repo.loadForecast { f ->
            if (!isOpen) return@loadForecast
            bind(f)
            if (f == null || repo.isStale()) refresh(force = true)
        }
    }

    fun close(animate: Boolean = true) {
        if (!isOpen) return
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

    private fun refresh(force: Boolean) {
        updated.setText(R.string.weather_updating)
        repo.refresh(force) { w ->
            if (!isOpen) return@refresh
            if (w != null) onUpdated(w)
            repo.loadForecast { f -> if (isOpen) bind(f, failed = w == null) }
        }
    }

    private fun bind(f: Forecast?, failed: Boolean = false) {
        if (f == null) {
            updated.setText(if (failed) R.string.weather_failed else R.string.weather_updating)
            return
        }
        val (icon, desc) = WeatherRepo.describe(f.code, f.hours.firstOrNull()?.let { f.isNight(it.time) } ?: false)
        root.findViewById<ImageView>(R.id.weather_now_icon).setImageResource(icon)
        text(R.id.weather_now_temp, WeatherRepo.formatTemp(f.temp))
        text(R.id.weather_now_desc, desc)
        f.days.firstOrNull { it.date == WeatherRepo.day(System.currentTimeMillis()) }?.let {
            text(R.id.weather_now_range, activity.getString(R.string.weather_today_range, WeatherRepo.formatTemp(it.min), WeatherRepo.formatTemp(it.max)))
        }
        text(R.id.weather_feels, WeatherRepo.formatTemp(f.feels))
        text(R.id.weather_wind, activity.getString(R.string.weather_wind_value, f.wind.toFloat(), WeatherRepo.windName(f.windDir)))
        text(R.id.weather_humidity, if (f.humidity >= 0) activity.getString(R.string.battery, f.humidity) else "—")
        bindHours(f)
        bindDays(f)
        val at = SimpleDateFormat("HH:mm", ru).format(Date(f.fetchedAt))
        updated.text = activity.getString(if (failed) R.string.weather_stale else R.string.weather_updated, at)
    }

    private fun bindHours(f: Forecast) {
        hours.removeAllViews()
        f.hours.forEachIndexed { i, h ->
            val col = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            col.addView(label(if (i == 0) activity.getString(R.string.weather_now) else h.time.substring(11, 13), 13f, if (i == 0) 0xFFFFFFFF.toInt() else 0xB3FFFFFF.toInt(), i == 0))
            col.addView(icon(WeatherRepo.describe(h.code, f.isNight(h.time)).first), LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                topMargin = dp(5)
                bottomMargin = dp(5)
            })
            col.addView(label(WeatherRepo.formatTemp(h.temp), 15f, 0xFFFFFFFF.toInt(), true))
            hours.addView(col, LinearLayout.LayoutParams(dp(56), LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun bindDays(f: Forecast) {
        days.removeAllViews()
        val weekMin = f.days.minOfOrNull { it.min } ?: 0.0
        val weekMax = f.days.maxOfOrNull { it.max } ?: 1.0
        val parse = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val dayName = SimpleDateFormat("EE", ru)
        val today = WeatherRepo.day(System.currentTimeMillis())
        f.days.forEachIndexed { i, d ->
            if (i > 0) days.addView(View(activity).apply { setBackgroundColor(activity.getColor(R.color.divider_soft)) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val name = if (d.date == today) activity.getString(R.string.weather_today)
            else runCatching { dayName.format(parse.parse(d.date)!!).replaceFirstChar { it.titlecase(ru) } }.getOrDefault(d.date)
            row.addView(label(name, 16f, 0xFFFFFFFF.toInt(), true).apply { gravity = Gravity.START },
                LinearLayout.LayoutParams(dp(92), LinearLayout.LayoutParams.WRAP_CONTENT))
            row.addView(icon(WeatherRepo.describe(d.code).first), LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) })
            row.addView(label(WeatherRepo.formatTemp(d.min), 15f, 0x99FFFFFF.toInt(), true).apply { gravity = Gravity.END },
                LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.WRAP_CONTENT))
            row.addView(TempRangeBar(activity).apply { set(d.min, d.max, weekMin, weekMax) },
                LinearLayout.LayoutParams(0, dp(5), 1f).apply {
                    marginStart = dp(14)
                    marginEnd = dp(14)
                })
            row.addView(label(WeatherRepo.formatTemp(d.max), 15f, 0xFFFFFFFF.toInt(), true).apply { gravity = Gravity.START },
                LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT))
            days.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(38)))
        }
    }

    private fun label(s: String, sizeSp: Float, color: Int, bold: Boolean) = TextView(activity).apply {
        text = s
        textSize = sizeSp
        setTextColor(color)
        gravity = Gravity.CENTER
        isSingleLine = true
        fontFeatureSettings = "tnum"
        if (bold) typeface = medium
    }

    private fun icon(res: Int) = ImageView(activity).apply {
        setImageResource(res)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun text(id: Int, s: String) {
        root.findViewById<TextView>(id).text = s
    }

    private fun dp(v: Int) = (v * density).toInt()
}
