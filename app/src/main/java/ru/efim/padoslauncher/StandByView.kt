package ru.efim.padoslauncher

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextClock
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Night clocks layer. Look, time, weather and charge live here, not in [LockActivity]. */
class StandByView(
    private val activity: LockActivity,
    private val host: FrameLayout,
) {
    private val app get() = activity.application as PadOSApp
    private var root: View? = null
    private var batteryPct = -1
    private var weatherKey = ""
    private var leaving = false
    private var live = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = bindBattery(intent)
    }
    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = bindDate()
    }

    val showing: Boolean get() = root != null && host.visibility == View.VISIBLE

    fun show() {
        leaving = false
        bindLayout()
        host.visibility = View.VISIBLE
        startLive()
        val face = root ?: return
        face.animate().cancel()
        face.alpha = 0f
        face.animate().alpha(1f).setDuration(180).start()
    }

    fun hide(animate: Boolean, then: (() -> Unit)? = null) {
        if (root == null || host.visibility != View.VISIBLE) {
            release()
            then?.invoke()
            return
        }
        if (leaving) return
        leaving = true
        val face = root
        face?.animate()?.cancel()
        if (!animate || face == null) {
            release()
            then?.invoke()
            return
        }
        face.animate().alpha(0f).setDuration(180).withEndAction {
            release()
            then?.invoke()
        }.start()
    }

    fun refreshLook() {
        val face = root ?: return
        if (leaving) return
        val color = StandByLook.color(app.layoutPrefs.standbyColor)
        val clock = face.findViewById<TextClock>(R.id.standby_clock)
        val style = app.layoutPrefs.standbyStyle
        clock.typeface = ClockStyle.typeface(activity, style)
        val base = activity.resources.getDimension(R.dimen.standby_clock)
        clock.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, base * ClockStyle.scale(style))
        clock.setTextColor(color)
        face.findViewById<TextView>(R.id.standby_date).setTextColor(StandByLook.withAlpha(color, 0xD1))
        face.findViewById<TextView>(R.id.standby_weather).setTextColor(StandByLook.withAlpha(color, 0xB8))
        face.findViewById<TextView>(R.id.standby_charge).setTextColor(StandByLook.withAlpha(color, 0x94))
        face.findViewById<ImageView>(R.id.standby_weather_icon).setColorFilter(StandByLook.withAlpha(color, 0xB8))
    }

    @SuppressLint("ClickableViewAccessibility")
    fun onTouch(ev: MotionEvent): Boolean {
        if (!showing) return false
        if (ev.actionMasked == MotionEvent.ACTION_UP) StandByController.leaveFromTouch()
        return true
    }

    fun release() {
        stopLive()
        root?.animate()?.cancel()
        root?.findViewById<ImageView?>(R.id.standby_wall)?.setImageDrawable(null)
        host.removeAllViews()
        host.visibility = View.GONE
        root = null
        leaving = false
        weatherKey = ""
    }

    private fun bindLayout() {
        host.removeAllViews()
        val face = LayoutInflater.from(activity).inflate(R.layout.activity_standby, host, false)
        host.addView(
            face,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        root = face
        paintWall()
        weatherKey = ""
        bindDate()
        bindWeather()
        if (batteryPct >= 0) {
            face.findViewById<TextView>(R.id.standby_charge).text = activity.getString(R.string.battery, batteryPct)
        }
        refreshLook()
    }

    private fun startLive() {
        if (live) return
        live = true
        activity.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::bindBattery)
        activity.registerReceiver(timeReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        })
        bindDate()
        bindWeather()
        refreshLook()
    }

    private fun stopLive() {
        if (!live) return
        live = false
        try { activity.unregisterReceiver(batteryReceiver) } catch (_: Exception) {}
        try { activity.unregisterReceiver(timeReceiver) } catch (_: Exception) {}
    }

    private fun paintWall() {
        val wall = root?.findViewById<ImageView>(R.id.standby_wall) ?: return
        val bitmap = Backdrop.current?.bitmap
        if (bitmap != null) {
            wall.setImageBitmap(bitmap)
        } else {
            app.loadBackdrop {
                if (!activity.isDestroyed && !leaving) {
                    root?.findViewById<ImageView>(R.id.standby_wall)?.let { view ->
                        Backdrop.current?.bitmap?.let { view.setImageBitmap(it) }
                    }
                }
            }
        }
    }

    private fun bindDate() {
        val date = root?.findViewById<TextView>(R.id.standby_date) ?: return
        date.text = SimpleDateFormat("EEEE, d MMMM", Locale("ru")).format(Date())
            .replaceFirstChar { it.titlecase(Locale("ru")) }
    }

    private fun bindWeather() {
        app.weather.cached()?.let(::paintWeather)
        app.weather.refresh(false) { weather ->
            if (!activity.isDestroyed && !leaving && weather != null) paintWeather(weather)
        }
    }

    private fun paintWeather(weather: Weather) {
        val face = root ?: return
        val (icon, text) = WeatherRepo.describe(weather.code, weather.isNightNow)
        val line = activity.getString(R.string.weather_line, WeatherRepo.formatTemp(weather.temp), text)
        val key = "$icon|$line"
        if (key == weatherKey) return
        weatherKey = key
        face.findViewById<ImageView>(R.id.standby_weather_icon).setImageResource(icon)
        face.findViewById<TextView>(R.id.standby_weather).text = line
        refreshLook()
    }

    private fun bindBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return
        val pct = level * 100 / scale
        if (pct == batteryPct) return
        batteryPct = pct
        root?.findViewById<TextView>(R.id.standby_charge)?.text = activity.getString(R.string.battery, pct)
    }
}
