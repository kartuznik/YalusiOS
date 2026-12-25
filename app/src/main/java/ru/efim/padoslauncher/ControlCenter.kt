package ru.efim.padoslauncher

import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast

/**
 * Binds the Control Center overlay: Wi-Fi and Bluetooth tiles, auto-rotate / «Не беспокоить» / night light,
 * the now-playing player, brightness and media volume.
 * Brightness and rotation need WRITE_SETTINGS (granted via appops); without it the system screen is opened once.
 * Night light needs WRITE_SECURE_SETTINGS (pm grant), «Не беспокоить» and the player need notification access;
 * without them the tiles open the system screens.
 *
 * Sliders stay at 60 fps: brightness is previewed on this window instantly, and the system writes
 * (a binder call plus a settings file write each) are throttled to one per [WRITE_INTERVAL_MS] with a final write on release.
 */
class ControlCenter(
    private val activity: Activity,
    private val root: View,
    private val hub: NotifyHub,
    onSettings: () -> Unit,
    private val onLeave: () -> Unit,
) {

    private val resolver = activity.contentResolver
    private val audio = activity.getSystemService(AudioManager::class.java)
    private val wifi = activity.applicationContext.getSystemService(WifiManager::class.java)
    private val bt: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private val main = Handler(Looper.getMainLooper())

    private val wifiCircle: ImageView = root.findViewById(R.id.cc_wifi_icon)
    private val wifiState: TextView = root.findViewById(R.id.cc_wifi_state)
    private val btCircle: ImageView = root.findViewById(R.id.cc_bt_icon)
    private val btState: TextView = root.findViewById(R.id.cc_bt_state)
    private val rotateCircle: ImageView = root.findViewById(R.id.cc_rotate_icon)
    private val dndCircle: ImageView = root.findViewById(R.id.cc_dnd_icon)
    private val nightCircle: ImageView = root.findViewById(R.id.cc_night_icon)
    private val playPause: ImageView = root.findViewById(R.id.cc_play)
    private val art: ImageView = root.findViewById(R.id.cc_art)
    private val track: TextView = root.findViewById(R.id.cc_track)
    private val artist: TextView = root.findViewById(R.id.cc_artist)
    private val progressTrack: View = root.findViewById(R.id.cc_progress_track)
    private val progress: View = root.findViewById(R.id.cc_progress)
    private val brightness: CapsuleSlider = root.findViewById(R.id.cc_brightness)
    private val volume: CapsuleSlider = root.findViewById(R.id.cc_volume)

    private val player = NowPlaying(activity, hub.component, ::showPlayer)
    private var open = false

    private var askedPermission = false
    private val brightnessWriter = Throttled { writeBrightness(it) }
    private val volumeWriter = Throttled { audio.setStreamVolume(AudioManager.STREAM_MUSIC, it, 0) }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = showBluetooth()
    }

    private val progressTick = object : Runnable {
        override fun run() {
            showProgress()
            if (open && player.isPlaying) main.postDelayed(this, PROGRESS_TICK_MS)
        }
    }

    init {
        root.findViewById<View>(R.id.cc_panel).apply {
            background = GlassDrawable.panel(activity, 30f)
            GlassDrawable.clip(this, 30f)
        }
        GlassDrawable.clip(art, 12f)
        progress.pivotX = 0f

        tile(R.id.cc_wifi, ::toggleWifi) { openSettings(Settings.ACTION_WIFI_SETTINGS) }
        tile(R.id.cc_bt, ::toggleBluetooth) { openSettings(Settings.ACTION_BLUETOOTH_SETTINGS) }
        tile(R.id.cc_rotate, ::toggleRotation, null)
        tile(R.id.cc_dnd, ::toggleDnd) { openSettings(ZEN_SETTINGS) }
        tile(R.id.cc_night, ::toggleNight) { openSettings(NIGHT_SETTINGS) }

        val media = listOf(
            root.findViewById<View>(R.id.cc_prev) to KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            playPause to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            root.findViewById<View>(R.id.cc_next) to KeyEvent.KEYCODE_MEDIA_NEXT,
        )
        media.forEach { (button, code) ->
            button.setOnClickListener { media(code) }
            PressSpring.attach(button, button, PressSpring.BUTTON)
        }
        root.findViewById<View>(R.id.cc_now).setOnClickListener { openPlayerApp() }

        val settingsRow = root.findViewById<View>(R.id.cc_settings)
        settingsRow.setOnClickListener { onSettings() }
        PressSpring.attach(settingsRow, settingsRow, PressSpring.TILE)

        brightness.icon = activity.getDrawable(R.drawable.ic_sun)
        brightness.max = 255
        brightness.onChange = { v ->
            previewBrightness(v)
            brightnessWriter.submit(v)
        }
        brightness.onRelease = { v ->
            brightnessWriter.flush(v)
            // The system value now matches the preview, so the window override can go without a visible jump.
            main.postDelayed({ previewBrightness(null) }, 250)
        }

        volume.icon = activity.getDrawable(R.drawable.ic_volume)
        volume.max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        volume.onChange = volumeWriter::submit
        volume.onRelease = volumeWriter::flush
    }

    private fun tile(id: Int, onTap: () -> Unit, onLong: (() -> Unit)?) {
        val v = root.findViewById<View>(id)
        v.setOnClickListener { onTap() }
        PressSpring.attach(v, v, PressSpring.TILE, onLongPress = onLong)
    }

    /** Reads the current system state and subscribes to live changes; called every time the panel opens. */
    fun start() {
        open = true
        showToggle(wifiCircle, wifiState, wifi.isWifiEnabled)
        showRotation()
        showBluetooth()
        showDnd()
        showNight()
        brightness.value = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        volume.value = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        activity.registerReceiver(btReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        hub.onFilterChanged = ::showDnd
        player.start()
        showPlayer()
    }

    /** Drops every subscription and the cached artwork holder; the panel is closed. */
    fun stop() {
        if (!open) return
        open = false
        main.removeCallbacks(progressTick)
        try {
            activity.unregisterReceiver(btReceiver)
        } catch (_: IllegalArgumentException) {
        }
        if (hub.onFilterChanged != null) hub.onFilterChanged = null
        player.stop()
        art.setImageResource(R.drawable.ic_music_note)
    }

    private fun showToggle(circle: ImageView, state: TextView?, on: Boolean) {
        if (on) circle.background = Accent.oval() else circle.setBackgroundResource(R.drawable.cc_circle_off)
        state?.setText(if (on) R.string.cc_on else R.string.cc_off)
    }

    private fun showRotation() =
        showToggle(rotateCircle, null, Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1)

    @SuppressLint("MissingPermission")
    private fun showBluetooth() {
        val a = bt
        if (a == null) {
            showToggle(btCircle, btState, false)
            btState.setText(R.string.cc_bt_none)
            return
        }
        val s = a.state
        showToggle(btCircle, btState, s == BluetoothAdapter.STATE_ON || s == BluetoothAdapter.STATE_TURNING_ON)
        when (s) {
            BluetoothAdapter.STATE_TURNING_ON -> btState.setText(R.string.cc_turning_on)
            BluetoothAdapter.STATE_TURNING_OFF -> btState.setText(R.string.cc_turning_off)
        }
    }

    private fun dndOn(): Boolean {
        val f = hub.interruptionFilter
        if (f != NotificationListenerService.INTERRUPTION_FILTER_UNKNOWN) {
            return f != NotificationListenerService.INTERRUPTION_FILTER_ALL
        }
        return Settings.Global.getInt(resolver, ZEN_MODE, 0) != 0
    }

    private fun showDnd() = showToggle(dndCircle, null, dndOn())

    private fun nightOn() = Settings.Secure.getInt(resolver, NIGHT_ACTIVATED, 0) == 1

    private fun showNight() = showToggle(nightCircle, null, nightOn())

    @SuppressLint("MissingPermission")
    private fun toggleBluetooth() {
        val a = bt ?: return openSettings(Settings.ACTION_BLUETOOTH_SETTINGS)
        val ok = try {
            if (a.isEnabled) a.disable() else a.enable()
        } catch (e: SecurityException) {
            false
        }
        if (!ok) return openSettings(Settings.ACTION_BLUETOOTH_SETTINGS)
        Haptics.tick(activity)
        showBluetooth()
    }

    private fun toggleDnd() {
        val filter = if (dndOn()) NotificationListenerService.INTERRUPTION_FILTER_ALL
        else NotificationListenerService.INTERRUPTION_FILTER_PRIORITY
        if (!hub.requestInterruptionFilter(filter)) return openSettings(ZEN_SETTINGS)
        Haptics.tick(activity)
        showToggle(dndCircle, null, filter != NotificationListenerService.INTERRUPTION_FILTER_ALL)
        main.postDelayed(::showDnd, 400)
    }

    private fun toggleNight() {
        if (activity.checkSelfPermission(WRITE_SECURE) != PackageManager.PERMISSION_GRANTED) {
            return openSettings(NIGHT_SETTINGS)
        }
        val on = !nightOn()
        try {
            Settings.Secure.putInt(resolver, NIGHT_ACTIVATED, if (on) 1 else 0)
        } catch (e: SecurityException) {
            return openSettings(NIGHT_SETTINGS)
        }
        Haptics.tick(activity)
        showToggle(nightCircle, null, on)
    }

    private fun openSettings(action: String) {
        try {
            activity.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            onLeave()
        } catch (e: Exception) {
            Toast.makeText(activity, R.string.cc_no_settings, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showPlayer() {
        if (!open) return
        val c = player.controller
        if (c == null) {
            track.setText(R.string.cc_nothing_playing)
            artist.text = null
            artist.visibility = View.GONE
            setArt(null)
            progressTrack.visibility = View.INVISIBLE
            playPause.setImageResource(if (audio.isMusicActive) R.drawable.ic_pause else R.drawable.ic_play)
            return
        }
        track.text = player.title ?: appLabel(c.packageName)
        artist.text = player.artist ?: if (player.title != null) appLabel(c.packageName) else null
        artist.visibility = if (artist.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        setArt(player.artwork())
        playPause.setImageResource(if (player.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        main.removeCallbacks(progressTick)
        progressTick.run()
    }

    private fun showProgress() {
        val p = player.progress
        progressTrack.visibility = if (p == null) View.INVISIBLE else View.VISIBLE
        progress.scaleX = p ?: 0f
    }

    private fun setArt(bitmap: android.graphics.Bitmap?) {
        if (bitmap != null) {
            art.setPadding(0, 0, 0, 0)
            art.scaleType = ImageView.ScaleType.CENTER_CROP
            art.setImageBitmap(bitmap)
        } else {
            val pad = (16 * activity.resources.displayMetrics.density).toInt()
            art.setPadding(pad, pad, pad, pad)
            art.scaleType = ImageView.ScaleType.FIT_CENTER
            art.setImageResource(R.drawable.ic_music_note)
        }
    }

    private fun appLabel(pkg: String): String = try {
        activity.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() }
    } catch (e: Exception) {
        pkg
    }

    private fun openPlayerApp() {
        val c = player.controller ?: return
        try {
            val pi = c.sessionActivity
            if (pi != null) pi.send()
            else activity.packageManager.getLaunchIntentForPackage(c.packageName)?.let {
                activity.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } ?: return
            onLeave()
        } catch (e: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun toggleWifi() {
        val on = !wifi.isWifiEnabled
        if (wifi.setWifiEnabled(on)) {
            Haptics.tick(activity)
            showToggle(wifiCircle, wifiState, on)
        }
    }

    @Suppress("DEPRECATION")
    private fun toggleRotation() {
        if (!canWriteSettings()) return
        val on = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0) != 1
        if (!on) {
            // Lock to the current orientation, as the system tile does, instead of jumping to portrait.
            Settings.System.putInt(resolver, Settings.System.USER_ROTATION, activity.windowManager.defaultDisplay.rotation)
        }
        Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, if (on) 1 else 0)
        Haptics.tick(activity)
        showToggle(rotateCircle, null, on)
    }

    /** null restores the system brightness for this window. */
    private fun previewBrightness(v: Int?) {
        val lp = activity.window.attributes
        lp.screenBrightness = v?.let { it.coerceAtLeast(MIN_BRIGHTNESS) / 255f }
            ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        activity.window.attributes = lp
    }

    private fun writeBrightness(v: Int) {
        if (!canWriteSettings()) return
        if (Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) != Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL) {
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        }
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, v.coerceAtLeast(MIN_BRIGHTNESS))
    }

    /** Through the session when one is visible, otherwise as media keys to whichever player takes them. */
    private fun media(code: Int) {
        Haptics.tick(activity)
        if (player.controller != null) {
            when (code) {
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> player.previous()
                KeyEvent.KEYCODE_MEDIA_NEXT -> player.next()
                else -> player.toggle()
            }
            return
        }
        val t = SystemClock.uptimeMillis()
        audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
        root.postDelayed(::showPlayer, 450)
    }

    private fun canWriteSettings(): Boolean {
        if (Settings.System.canWrite(activity)) return true
        if (!askedPermission) {
            askedPermission = true
            Toast.makeText(activity, R.string.cc_need_write_settings, Toast.LENGTH_LONG).show()
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + activity.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        return false
    }

    /** Writes at most once per [WRITE_INTERVAL_MS]; the latest value always lands, [flush] writes immediately. */
    private inner class Throttled(private val write: (Int) -> Unit) {
        private var lastAt = 0L
        private var pendingValue = -1
        private val tick = Runnable {
            if (pendingValue >= 0) commit(pendingValue)
        }

        fun submit(v: Int) {
            val now = SystemClock.uptimeMillis()
            if (now - lastAt >= WRITE_INTERVAL_MS) {
                commit(v)
            } else {
                if (pendingValue < 0) main.postDelayed(tick, WRITE_INTERVAL_MS - (now - lastAt))
                pendingValue = v
            }
        }

        fun flush(v: Int) {
            main.removeCallbacks(tick)
            commit(v)
        }

        private fun commit(v: Int) {
            pendingValue = -1
            lastAt = SystemClock.uptimeMillis()
            write(v)
        }
    }

    private companion object {
        const val MIN_BRIGHTNESS = 10
        const val WRITE_INTERVAL_MS = 50L
        const val PROGRESS_TICK_MS = 1000L
        const val ZEN_MODE = "zen_mode"
        const val NIGHT_ACTIVATED = "night_display_activated"
        const val ZEN_SETTINGS = "android.settings.ZEN_MODE_SETTINGS"
        const val NIGHT_SETTINGS = "android.settings.NIGHT_DISPLAY_SETTINGS"
        const val WRITE_SECURE = "android.permission.WRITE_SECURE_SETTINGS"
    }
}
