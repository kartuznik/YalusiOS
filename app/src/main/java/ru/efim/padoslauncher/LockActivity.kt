package ru.efim.padoslauncher

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ImageView
import android.widget.TextClock
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** Full-screen lock. Swipe up follows the finger and returns to the previous task. */
class LockActivity : AppCompatActivity() {

    private val app get() = application as PadOSApp
    private val main = Handler(Looper.getMainLooper())
    private lateinit var shift: View
    private lateinit var notes: View
    private lateinit var player: View
    private lateinit var clockBlock: View
    private lateinit var chargeHost: View
    private lateinit var chargeLabel: TextView
    private lateinit var chargeBattery: ChargeBatteryView
    private lateinit var lockLeft: ImageView
    private lateinit var lockRight: ImageView
    private var center: NotificationCenter? = null
    private var playing: NowPlaying? = null
    private var statusMonitor: StatusMonitor? = null
    private var downY = 0f
    private var downX = 0f
    private var dragging = false
    private var charging = false
    private var batteryPct = 0
    private var chargePending = false
    private var chargeShowing = false
    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = bindBattery(intent)
    }
    private val wifiReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = bindWifi()
    }
    private val hideBars = Runnable { if (!isFinishing) applyImmersive() }
    private val endCharge = Runnable { hideCharge() }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        setupWindow()
        setContentView(R.layout.activity_lock)
        shift = findViewById(R.id.lock_shift)
        notes = findViewById(R.id.lock_notes)
        player = findViewById(R.id.lock_player)
        clockBlock = findViewById(R.id.lock_clock_block)
        chargeHost = findViewById(R.id.lock_charge)
        chargeLabel = findViewById(R.id.lock_charge_label)
        chargeBattery = findViewById(R.id.lock_charge_battery)
        lockLeft = findViewById(R.id.lock_left)
        lockRight = findViewById(R.id.lock_right)

        val clock = findViewById<TextClock>(R.id.lock_clock)
        ClockStyle.apply(clock, app.layoutPrefs.clockStyle)

        findViewById<TextView>(R.id.lock_date).text =
            SimpleDateFormat("EEEE, d MMMM", Locale("ru")).format(Date()).replaceFirstChar { it.titlecase(Locale("ru")) }

        val density = resources.displayMetrics.density
        findViewById<ImageView>(R.id.status_battery).setImageDrawable(BatteryGlyph(this, density, showPercentInside = true))
        findViewById<ImageView>(R.id.status_wifi).setImageDrawable(WifiGlyph(density))
        statusMonitor = StatusMonitor(this) { findViewById<StatusIconsView>(R.id.status_icons).set(it) }

        player.background = GlassDrawable.light(this, 22f)
        GlassDrawable.clip(player, 22f)
        findViewById<View>(R.id.lock_bar).background = GradientDrawable().apply {
            cornerRadius = 4f * density
            setColor(0x99FFFFFF.toInt())
        }

        notes.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) center?.fitEmbedded()
        }
        center = NotificationCenter(
            this, notes, app.notify, app.icons, { pkg -> app.appList?.firstOrNull { it.pkg == pkg } },
            ::openItem, {}, {}, {},
        ).also {
            it.embedded = true
            it.open()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = Unit
        })

        if (savedInstanceState == null) takeCharge(intent)
        else intent.removeExtra(LockController.EXTRA_CHARGE)
        LockController.noteShown(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        setupWindow()
        takeCharge(intent)
        if (chargePending) showCharge()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) setupWindow()
    }

    /** «Домой» and «Обзор» must not leave the system lock on screen. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (LockController.shouldShow(this)) LockController.show(this, charge = false)
    }

    /** The charging battery is shown once. A later recreate, including a turn of the screen, must not replay it. */
    private fun takeCharge(intent: Intent) {
        if (!intent.getBooleanExtra(LockController.EXTRA_CHARGE, false)) return
        intent.removeExtra(LockController.EXTRA_CHARGE)
        setIntent(intent)
        chargePending = true
    }

    override fun onResume() {
        super.onResume()
        setupWindow()
        statusMonitor?.start()
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::bindBattery)
        registerReceiver(wifiReceiver, IntentFilter(WifiManager.RSSI_CHANGED_ACTION))
        bindWifi()
        bindWeather()
        startPlayer()
        bindButtons()
        Torch.watch(this) { paintTorch() }
        if (chargePending) showCharge()
        if (!LockController.shouldShow(this)) finish()
    }

    override fun onPause() {
        statusMonitor?.stop()
        Torch.unwatch()
        try { unregisterReceiver(batteryReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(wifiReceiver) } catch (_: Exception) {}
        playing?.stop()
        super.onPause()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        center?.release()
        center = null
        playing?.stop()
        playing = null
        statusMonitor?.stop()
        statusMonitor = null
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) LockController.onTouch()
        if (dragging) {
            onShiftTouch(ev)
            return true
        }
        val handled = super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_MOVE || ev.actionMasked == MotionEvent.ACTION_UP) {
            if (onShiftTouch(ev)) return true
        } else if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            onShiftTouch(ev)
        }
        return handled
    }

    private fun onShiftTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = e.rawY
                downX = e.rawX
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = e.rawY - downY
                val dx = e.rawX - downX
                if (!dragging && dy < -touchSlop && abs(dy) > abs(dx) && !notesBusy()) dragging = true
                if (dragging) {
                    shift.translationY = dy.coerceAtMost(0f)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    val up = -shift.translationY
                    if (up > shift.height * 0.18f) unlock()
                    else shift.animate().translationY(0f).setDuration(180).start()
                    dragging = false
                    return true
                }
            }
        }
        return dragging
    }

    private fun notesBusy(): Boolean {
        val list = findViewById<MaxHeightRecyclerView>(R.id.nc_list)
        return list.canScrollVertically(-1) || list.canScrollVertically(1)
    }

    private fun unlock() {
        LockController.unlocked()
        shift.animate().translationY(-shift.height.toFloat()).alpha(0.2f).setDuration(180).withEndAction {
            leaveLock { finish(); overridePendingTransition(0, 0) }
        }.start()
    }

    private fun openItem(item: NotifyHub.Item) {
        LockController.unlocked()
        leaveLock {
            try {
                item.intent?.send()
            } catch (_: Exception) {
            }
            if (item.autoCancel && item.clearable) app.notify.cancel(listOf(item.key))
            finish()
        }
    }

    /**
     * The system lock stays on even after the swipe setting is off. Leaving our screen
     * without dismissing it puts that lock back on top of the previous app.
     */
    private fun leaveLock(then: () -> Unit) {
        val kg = getSystemService(KeyguardManager::class.java)
        if (kg == null || !kg.isKeyguardLocked) {
            then()
            return
        }
        kg.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = then()
            override fun onDismissCancelled() = then()
            override fun onDismissError() = then()
        })
    }

    private fun bindButtons() {
        bindButton(lockLeft, app.layoutPrefs.lockLeft)
        bindButton(lockRight, app.layoutPrefs.lockRight)
        paintTorch()
    }

    private fun bindButton(view: ImageView, choice: String) {
        val show = when (choice) {
            LockController.BTN_NONE -> false
            LockController.BTN_TORCH -> Torch.available(this)
            LockController.BTN_NOTE -> true
            else -> packageManager.getLaunchIntentForPackage(choice) != null
        }
        view.animate().cancel()
        view.scaleX = 1f
        view.scaleY = 1f
        if (!show) {
            view.visibility = View.GONE
            view.setOnTouchListener(null)
            return
        }
        view.visibility = View.VISIBLE
        view.tag = choice
        when (choice) {
            LockController.BTN_TORCH -> paintTorchButton(view)
            LockController.BTN_NOTE -> {
                view.background = GlassDrawable.light(this, 32f)
                view.setImageResource(R.drawable.ic_lock_note)
            }
            else -> {
                view.background = GlassDrawable.light(this, 32f)
                val info = app.appList?.firstOrNull { it.pkg == choice }
                    ?: app.appRepo.load().firstOrNull { it.pkg == choice }
                if (info != null) app.icons.load(info, view) else view.visibility = View.GONE
            }
        }
        val fire = Runnable {
            Haptics.longPress(this)
            runChoice(choice)
        }
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).start()
                    main.postDelayed(fire, 480)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(fire)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    true
                }
                else -> true
            }
        }
    }

    private fun paintTorch() {
        if (lockLeft.tag == LockController.BTN_TORCH && lockLeft.visibility == View.VISIBLE) paintTorchButton(lockLeft)
        if (lockRight.tag == LockController.BTN_TORCH && lockRight.visibility == View.VISIBLE) paintTorchButton(lockRight)
    }

    private fun paintTorchButton(view: ImageView) {
        if (Torch.on) {
            val density = resources.displayMetrics.density
            view.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xF2F5F5F7.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), 0x66FFFFFF)
            }
            view.setImageResource(R.drawable.ic_flashlight_on)
        } else {
            view.background = GlassDrawable.light(this, 32f)
            view.setImageResource(R.drawable.ic_flashlight)
        }
    }

    private fun runChoice(choice: String) {
        when (choice) {
            LockController.BTN_TORCH -> {
                Torch.toggle(this)
                paintTorch()
            }
            LockController.BTN_NOTE -> {
                LockController.unlocked()
                leaveLock {
                    startActivity(
                        Intent(this, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            .putExtra(LockController.EXTRA_NOTE, true),
                    )
                    finish()
                }
            }
            else -> {
                val launch = packageManager.getLaunchIntentForPackage(choice) ?: return
                LockController.unlocked()
                leaveLock {
                    startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    finish()
                }
            }
        }
    }

    private fun startPlayer() {
        val now = NowPlaying(this, app.notify.component) { bindPlayer() }
        playing = now
        if (!now.start()) player.visibility = View.GONE
    }

    private fun bindPlayer() {
        val now = playing ?: return
        if (!now.isPlaying) {
            player.visibility = View.GONE
            return
        }
        player.visibility = View.VISIBLE
        findViewById<TextView>(R.id.lock_track).text = now.title ?: ""
        findViewById<TextView>(R.id.lock_artist).text = now.artist ?: ""
        val art = findViewById<ImageView>(R.id.lock_art)
        val bmp = now.artwork()
        if (bmp != null) art.setImageBitmap(bmp) else art.setImageResource(R.drawable.ic_music_note)
        findViewById<ImageView>(R.id.lock_play).setOnClickListener { now.toggle() }
        val p = now.progress ?: 0f
        findViewById<View>(R.id.lock_progress).apply {
            pivotX = 0f
            scaleX = p
            background = getDrawable(R.drawable.cc_progress_fill)
        }
    }

    private fun bindBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        batteryPct = level * 100 / scale
        (findViewById<ImageView>(R.id.status_battery).drawable as? BatteryGlyph)?.set(batteryPct, charging)
        if (chargeShowing) bindCharge()
        bindMeta()
    }

    private fun bindCharge() {
        chargeLabel.text = getString(R.string.lock_charge_now, batteryPct)
        chargeBattery.percent = batteryPct
    }

    private fun bindWeather() {
        app.weather.cached()?.let { bindMeta(it) }
        app.weather.refresh(false) { if (!isDestroyed && it != null) bindMeta(it) }
    }

    private fun bindMeta(w: Weather? = app.weather.cached()) {
        val weather = w?.let {
            val (_, text) = WeatherRepo.describe(it.code, it.isNightNow)
            getString(R.string.weather_line, WeatherRepo.formatTemp(it.temp), text)
        }
        val charge = if (charging) getString(R.string.lock_charging, batteryPct) else null
        findViewById<TextView>(R.id.lock_meta).text = listOfNotNull(weather, charge).joinToString("   ·   ")
    }

    @Suppress("DEPRECATION")
    private fun bindWifi() {
        val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        val info = if (wm.isWifiEnabled) wm.connectionInfo else null
        val connected = info != null && info.networkId != -1
        (findViewById<ImageView>(R.id.status_wifi).drawable as? WifiGlyph)
            ?.set(if (connected) WifiManager.calculateSignalLevel(info!!.rssi, 4) else -1)
    }

    /** Clock, date and weather fade out. Notifications and the player stay as they are. */
    private fun showCharge() {
        if (!chargePending && chargeShowing) return
        chargePending = false
        chargeShowing = true
        bindCharge()
        main.removeCallbacks(endCharge)
        clockBlock.animate().cancel()
        chargeHost.animate().cancel()
        chargeHost.visibility = View.VISIBLE
        chargeHost.alpha = 0f
        chargeHost.scaleX = 0.94f
        chargeHost.scaleY = 0.94f
        clockBlock.animate().alpha(0f).setDuration(220).start()
        chargeHost.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(240).start()
        main.postDelayed(endCharge, 2220)
    }

    private fun hideCharge() {
        if (!chargeShowing) return
        chargeHost.animate().alpha(0f).setDuration(280).withEndAction {
            chargeHost.visibility = View.GONE
            chargeHost.scaleX = 1f
            chargeHost.scaleY = 1f
            chargeShowing = false
        }.start()
        clockBlock.animate().alpha(1f).setDuration(280).start()
    }

    @Suppress("DEPRECATION")
    private fun setupWindow() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        applyImmersive()
        window.decorView.setOnSystemUiVisibilityChangeListener { visibility ->
            val hidden = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN
            if (visibility and hidden != hidden) {
                applyImmersive()
                main.removeCallbacks(hideBars)
                main.postDelayed(hideBars, 80)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun applyImmersive() {
        window.decorView.systemUiVisibility = IMMERSIVE
    }

    private companion object {
        @Suppress("DEPRECATION")
        const val IMMERSIVE = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }
}
