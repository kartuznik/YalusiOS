package ru.efim.padoslauncher

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** [sunrise] / [sunset] are minutes of the local day of the fetch, -1 when unknown. */
data class Weather(val temp: Double, val code: Int, val fetchedAt: Long, val sunrise: Int = -1, val sunset: Int = -1) {
    val isNightNow: Boolean
        get() = Calendar.getInstance().let { WeatherRepo.isNight(it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE), sunrise, sunset) }
}

data class Forecast(
    val temp: Double,
    val feels: Double,
    val code: Int,
    val wind: Double,
    val windDir: Int,
    val humidity: Int,
    val hours: List<Hour>,
    val days: List<Day>,
    val fetchedAt: Long,
) {
    /** [time] is local «yyyy-MM-ddTHH:mm». */
    data class Hour(val time: String, val temp: Double, val code: Int)

    /** [date] is local «yyyy-MM-dd»; [sunrise] / [sunset] in minutes of that day, -1 when unknown. */
    data class Day(val date: String, val code: Int, val min: Double, val max: Double, val sunrise: Int = -1, val sunset: Int = -1)

    /** Night for an hourly slot «yyyy-MM-ddTHH:mm», by that day's sunrise and sunset. */
    fun isNight(time: String): Boolean {
        val day = days.firstOrNull { it.date == time.take(10) } ?: days.firstOrNull()
        return WeatherRepo.isNight(WeatherRepo.minutes(time), day?.sunrise ?: -1, day?.sunset ?: -1)
    }
}

/**
 * Open-Meteo weather for Volgograd. Fetched only on demand from the visible screen, TTL 60 min.
 * The pill reads the compact prefs; the forecast sheet parses the whole cached answer from a small file.
 */
class WeatherRepo(context: Context) {

    private val prefs = context.getSharedPreferences("weather", Context.MODE_PRIVATE)
    private val file = File(context.filesDir, "forecast.json")
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var inFlight = false
    private var lastAttempt = 0L
    private val waiting = ArrayList<(Weather?) -> Unit>()

    fun cached(): Weather? {
        if (!prefs.contains(KEY_AT)) return null
        return Weather(
            prefs.getFloat(KEY_TEMP, 0f).toDouble(), prefs.getInt(KEY_CODE, -1), prefs.getLong(KEY_AT, 0L),
            prefs.getInt(KEY_RISE, -1), prefs.getInt(KEY_SET, -1),
        )
    }

    /** Older than the TTL, or fetched on an earlier Moscow day: «Сегодня» and sunrise/sunset would be yesterday's. */
    fun isStale(): Boolean {
        val w = cached() ?: return true
        val now = System.currentTimeMillis()
        return now - w.fetchedAt > TTL_MS || day(w.fetchedAt) != day(now)
    }

    /** [force] = user asked; otherwise respects the 60 min TTL and a retry back-off. */
    fun refresh(force: Boolean, callback: (Weather?) -> Unit) {
        val now = System.currentTimeMillis()
        if (inFlight) {
            if (force) waiting += callback
            return
        }
        if (!force && (!isStale() || now - lastAttempt < RETRY_MS)) return
        inFlight = true
        lastAttempt = now
        waiting += callback
        executor.execute {
            val w = try {
                fetch()
            } catch (e: Exception) {
                null
            }
            if (w != null) {
                prefs.edit()
                    .putFloat(KEY_TEMP, w.temp.toFloat())
                    .putInt(KEY_CODE, w.code)
                    .putLong(KEY_AT, w.fetchedAt)
                    .putInt(KEY_RISE, w.sunrise)
                    .putInt(KEY_SET, w.sunset)
                    .apply()
            }
            main.post {
                inFlight = false
                val all = waiting.toList()
                waiting.clear()
                all.forEach { it(w) }
            }
        }
    }

    /** Parses the cached answer off the main thread. */
    fun loadForecast(callback: (Forecast?) -> Unit) {
        executor.execute {
            val f = try {
                parse(file.readText(), prefs.getLong(KEY_AT, 0L))
            } catch (e: Exception) {
                null
            }
            main.post { callback(f) }
        }
    }

    private fun fetch(): Weather {
        val conn = URL(URL_STRING).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${conn.responseCode}")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val current = json.getJSONObject("current")
            val daily = json.optJSONObject("daily")
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(body)
            tmp.renameTo(file)
            return Weather(
                current.getDouble("temperature_2m"), current.getInt("weather_code"), System.currentTimeMillis(),
                minutes(daily?.optJSONArray("sunrise")?.optString(0)), minutes(daily?.optJSONArray("sunset")?.optString(0)),
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(body: String, fetchedAt: Long): Forecast {
        val root = JSONObject(body)
        val c = root.getJSONObject("current")
        val h = root.getJSONObject("hourly")
        val ht = h.getJSONArray("time")
        val htemp = h.getJSONArray("temperature_2m")
        val hcode = h.getJSONArray("weather_code")
        val nowHour = SimpleDateFormat("yyyy-MM-dd'T'HH:00", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone(TZ) }.format(Date())
        val start = (0 until ht.length()).firstOrNull { ht.getString(it) >= nowHour } ?: 0
        val hours = (start until minOf(ht.length(), start + HOURS)).map {
            Forecast.Hour(ht.getString(it), htemp.getDouble(it), hcode.getInt(it))
        }
        val d = root.getJSONObject("daily")
        val dt = d.getJSONArray("time")
        // A cache from before midnight still lists yesterday first; past days are dropped.
        val today = day(System.currentTimeMillis())
        val days = (0 until dt.length()).filter { dt.getString(it) >= today }.map {
            Forecast.Day(
                dt.getString(it),
                d.getJSONArray("weather_code").getInt(it),
                d.getJSONArray("temperature_2m_min").getDouble(it),
                d.getJSONArray("temperature_2m_max").getDouble(it),
                minutes(d.optJSONArray("sunrise")?.optString(it)),
                minutes(d.optJSONArray("sunset")?.optString(it)),
            )
        }
        return Forecast(
            temp = c.getDouble("temperature_2m"),
            feels = c.optDouble("apparent_temperature", c.getDouble("temperature_2m")),
            code = c.getInt("weather_code"),
            wind = c.optDouble("wind_speed_10m", 0.0),
            windDir = c.optInt("wind_direction_10m", 0),
            humidity = c.optInt("relative_humidity_2m", -1),
            hours = hours,
            days = days,
            fetchedAt = fetchedAt,
        )
    }

    companion object {
        private const val TTL_MS = 60 * 60 * 1000L
        private const val RETRY_MS = 10 * 60 * 1000L
        private const val HOURS = 24
        private const val TZ = "Europe/Moscow"
        private const val KEY_TEMP = "temp"
        private const val KEY_CODE = "code"
        private const val KEY_AT = "at"
        private const val KEY_RISE = "sunrise"
        private const val KEY_SET = "sunset"
        private const val URL_STRING =
            "https://api.open-meteo.com/v1/forecast?latitude=48.708&longitude=44.5133" +
                "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m,wind_direction_10m" +
                "&hourly=temperature_2m,weather_code" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,sunrise,sunset" +
                "&wind_speed_unit=ms&forecast_days=5&timezone=Europe%2FMoscow"

        /** «yyyy-MM-dd» of [millis] in Moscow time, the forecast's own day format. */
        fun day(millis: Long): String =
            SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone(TZ) }.format(Date(millis))

        fun formatTemp(t: Double): String {
            val r = t.roundToInt()
            return if (r < 0) "\u2212${-r}°" else "$r°"
        }

        /** Meteorological direction (where the wind blows from) → «С», «СВ», … */
        fun windName(deg: Int): String {
            val names = arrayOf("С", "СВ", "В", "ЮВ", "Ю", "ЮЗ", "З", "СЗ")
            return names[(((deg % 360) + 360 + 22) % 360) / 45]
        }

        /** «…THH:mm» (or «HH:mm») → minutes of the day; -1 when missing. */
        fun minutes(time: String?): Int {
            val hm = time?.substringAfter('T', time)?.takeIf { it.length >= 5 } ?: return -1
            return (hm.substring(0, 2).toIntOrNull() ?: return -1) * 60 + (hm.substring(3, 5).toIntOrNull() ?: return -1)
        }

        /** Without sunrise/sunset from the forecast, 06:00–18:00 counts as day. */
        fun isNight(minute: Int, sunrise: Int, sunset: Int): Boolean {
            val rise = if (sunrise >= 0) sunrise else 6 * 60
            val set = if (sunset >= 0) sunset else 18 * 60
            return minute < rise || minute >= set
        }

        /** WMO weather code → vector icon + Russian description; clear and mostly clear get a moon at night. */
        fun describe(code: Int, night: Boolean = false): Pair<Int, String> = when (code) {
            0 -> (if (night) R.drawable.ic_wx_clear_night else R.drawable.ic_wx_clear) to "Ясно"
            1 -> (if (night) R.drawable.ic_wx_partly_night else R.drawable.ic_wx_partly) to "Малооблачно"
            2 -> (if (night) R.drawable.ic_wx_partly_night else R.drawable.ic_wx_partly) to "Переменная облачность"
            3 -> R.drawable.ic_wx_cloudy to "Пасмурно"
            45, 48 -> R.drawable.ic_wx_fog to "Туман"
            51, 53, 55 -> R.drawable.ic_wx_rain to "Морось"
            56, 57 -> R.drawable.ic_wx_rain to "Ледяная морось"
            61, 63, 65 -> R.drawable.ic_wx_rain to "Дождь"
            66, 67 -> R.drawable.ic_wx_rain to "Ледяной дождь"
            71, 73, 75 -> R.drawable.ic_wx_snow to "Снег"
            77 -> R.drawable.ic_wx_snow to "Снежная крупа"
            80, 81, 82 -> R.drawable.ic_wx_rain to "Ливень"
            85, 86 -> R.drawable.ic_wx_snow to "Снегопад"
            95 -> R.drawable.ic_wx_storm to "Гроза"
            96, 99 -> R.drawable.ic_wx_storm to "Гроза с градом"
            else -> R.drawable.ic_wx_temp to "Погода"
        }
    }
}
