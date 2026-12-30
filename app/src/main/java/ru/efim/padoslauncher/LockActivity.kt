package ru.efim.padoslauncher

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextClock
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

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
    private lateinit var standbyHost: FrameLayout
    private var standbyView: StandByView? = null
    private var center: NotificationCenter? = null
    private var playing: NowPlaying? = null
    private var statusMonitor: StatusMonitor? = null
    private var downY = 0f
    private var downX = 0f
    private var dragging = false
    /** Палец лёг на список, который можно прокрутить: жест листает список, а не разблокирует. */
    private var listGesture = false
    private var passingCancel = false
    private var charging = false
    private var batteryPct = 0
    private var chargePending = false
    private var chargeShowing = false
    /** Живые подписки и список уведомлений включены только при горящем экране. */
    private var live = false
    private var centerOpen = false
    private var holdFire: Runnable? = null
    private var holdButton: View? = null
    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }
    private val doubleTapTimeout by lazy { ViewConfiguration.getDoubleTapTimeout().toLong() }
    private val doubleTapStill by lazy { 24f * resources.displayMetrics.density }
    private val doubleTapNear by lazy { 48f * resources.displayMetrics.density }
    private var lastLockTapAt = 0L
    private var lastLockTapX = 0f
    private var lastLockTapY = 0f
    private var lockTapDownX = 0f
    private var lockTapDownY = 0f

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = bindBattery(intent)
    }
    private val wifiReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = bindWifi()
    }
    private val hideBars = Runnable { if (!isFinishing) applyImmersive() }
    private val endCharge = Runnable { hideCharge() }
    private val dateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = bindDate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        // Старт при погашенном экране не должен его включать. Зарядка будит экран отдельно.
        setTurnScreenOn(false)
        holdOrientation()
        prepareGlass()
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
        standbyHost = findViewById(R.id.lock_standby)
        standbyView = StandByView(this, standbyHost)

        val clock = findViewById<TextClock>(R.id.lock_clock)
        ClockStyle.apply(clock, app.layoutPrefs.clockStyle)

        bindDate()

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
        ).also { it.embedded = true }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (standbyView?.showing == true) StandByController.leaveFromTouch()
            }
        })

        if (savedInstanceState == null) takeCharge(intent)
        else intent.removeExtra(LockController.EXTRA_CHARGE)
        LockController.markLock(true)
        LockController.onScreenOn = { enterLive() }
        LockController.onDismiss = { if (!isFinishing) finish() }
        StandByController.attach(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        holdOrientation()
        setupWindow()
        takeCharge(intent)
        if (chargePending && screenOn()) showCharge()
        StandByController.attach(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) setupWindow()
    }

    /** «Домой» and «Обзор» must not leave the system lock on screen. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (screenOn() && LockController.shouldShow(this)) {
            LockController.markCovered()
            LockController.show(this, charge = false)
        }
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
        if (!LockController.shouldShow(this)) {
            finish()
            return
        }
        LockController.markLockFront(true)
        if (screenOn()) enterLive() else leaveLive()
        if (standbyView?.showing == true) applyStandByWindow()
    }

    override fun onPause() {
        LockController.markLockFront(false)
        cancelHold()
        leaveLive()
        super.onPause()
    }

    override fun onDestroy() {
        StandByController.onChargeOverlay(false)
        standbyView?.release()
        standbyView = null
        StandByController.detach(this, keep = isChangingConfigurations)
        LockController.markLock(false)
        if (LockController.onScreenOn != null) LockController.onScreenOn = null
        if (LockController.onDismiss != null) LockController.onDismiss = null
        leaveLive()
        main.removeCallbacksAndMessages(null)
        center?.release()
        center = null
        centerOpen = false
        statusMonitor?.stop()
        statusMonitor = null
        super.onDestroy()
    }

    private fun screenOn() = getSystemService(PowerManager::class.java)?.isInteractive == true

    /** Пока экран погашен, блокировка уже создана, но часы, погоду и уведомления не обновляет. */
    private fun enterLive() {
        if (isFinishing || !screenOn() || !LockController.shouldShow(this)) return
        if (!live) {
            live = true
            statusMonitor?.start()
            registerReceiver(dateReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            })
            registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::bindBattery)
            registerReceiver(wifiReceiver, IntentFilter(WifiManager.RSSI_CHANGED_ACTION))
            startPlayer()
            Torch.watch(this) { paintTorch() }
            if (!centerOpen) {
                centerOpen = true
                center?.open()
            } else {
                center?.resumeEmbedded()
            }
        }
        bindDate()
        bindWifi()
        bindWeather()
        bindButtons()
        if (chargePending) showCharge()
        // Первый кадр после включения остаётся в той ориентации, в которой экран погас.
        main.postDelayed({ if (!isFinishing && screenOn()) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }, 400)
    }

    private fun cancelHold() {
        holdFire?.let { main.removeCallbacks(it) }
        holdFire = null
        holdButton?.animate()?.cancel()
        holdButton?.scaleX = 1f
        holdButton?.scaleY = 1f
        holdButton = null
    }

    private fun leaveLive() {
        cancelHold()
        if (!live) return
        live = false
        statusMonitor?.stop()
        Torch.unwatch()
        try { unregisterReceiver(dateReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(batteryReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(wifiReceiver) } catch (_: Exception) {}
        playing?.stop()
        playing = null
        if (centerOpen) center?.holdEmbedded()
    }

    private fun holdOrientation() {
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (standbyView?.showing == true) return standbyView?.onTouch(ev) == true
        if (passingCancel) return super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            LockController.onTouch()
            lockTapDownX = ev.rawX
            lockTapDownY = ev.rawY
        }
        if (dragging) {
            lastLockTapAt = 0L
            onShiftTouch(ev)
            return true
        }
        val handled = super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_MOVE ||
            ev.actionMasked == MotionEvent.ACTION_UP ||
            ev.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            if (onShiftTouch(ev)) {
                lastLockTapAt = 0L
                return true
            }
        } else if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            onShiftTouch(ev)
        }
        if (ev.actionMasked == MotionEvent.ACTION_MOVE &&
            hypot(ev.rawX - lockTapDownX, ev.rawY - lockTapDownY) > doubleTapStill
        ) {
            lastLockTapAt = 0L
        }
        if (ev.actionMasked == MotionEvent.ACTION_UP) considerLockDoubleTap(ev)
        if (ev.actionMasked == MotionEvent.ACTION_CANCEL ||
            ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN
        ) {
            lastLockTapAt = 0L
        }
        return handled
    }

    /** Second still tap on empty lock space turns the screen off. Swipe, list, player and buttons do not. */
    private fun considerLockDoubleTap(ev: MotionEvent) {
        val eligible = app.layoutPrefs.doubleTapLock && !dragging && !listGesture &&
            hypot(ev.rawX - lockTapDownX, ev.rawY - lockTapDownY) <= doubleTapStill &&
            isEmptyLockSpot(lockTapDownX, lockTapDownY) && isEmptyLockSpot(ev.rawX, ev.rawY)
        if (!eligible) {
            lastLockTapAt = 0L
            return
        }
        val now = android.os.SystemClock.uptimeMillis()
        val near = hypot(ev.rawX - lastLockTapX, ev.rawY - lastLockTapY) <= doubleTapNear
        if (lastLockTapAt != 0L && now - lastLockTapAt <= doubleTapTimeout && near) {
            lastLockTapAt = 0L
            if (app.layoutPrefs.standbyCharge) StandByController.openFromGesture(this)
            else if (LockController.adminActive(this)) LockController.lockScreen(this)
            else LockController.requestAdmin(this)
            return
        }
        lastLockTapAt = now
        lastLockTapX = ev.rawX
        lastLockTapY = ev.rawY
    }

    private fun isEmptyLockSpot(x: Float, y: Float): Boolean {
        val blockers = listOfNotNull(
            findViewById<View>(R.id.nc_list),
            player,
            lockLeft,
            lockRight,
        )
        return blockers.none { hitsLock(it, x, y) }
    }

    private fun hitsLock(v: View, x: Float, y: Float): Boolean {
        if (!v.isShown) return false
        val loc = IntArray(2).also(v::getLocationOnScreen)
        return x >= loc[0] && x < loc[0] + v.width && y >= loc[1] && y < loc[1] + v.height
    }

    private fun onShiftTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = e.rawY
                downX = e.rawX
                dragging = false
                listGesture = touchOnScrollableList(e)
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = e.rawY - downY
                val dx = e.rawX - downX
                if (!dragging && !listGesture && dy < -touchSlop && abs(dy) > abs(dx)) {
                    // Дочерние view не должны успеть нажать или удержать кнопку.
                    cancelChildren(e)
                    dragging = true
                }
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

    private fun touchOnScrollableList(e: MotionEvent): Boolean {
        val list = findViewById<MaxHeightRecyclerView>(R.id.nc_list)
        if (!list.canScrollVertically(-1) && !list.canScrollVertically(1)) return false
        val loc = IntArray(2)
        list.getLocationOnScreen(loc)
        return e.rawX >= loc[0] && e.rawX < loc[0] + list.width &&
            e.rawY >= loc[1] && e.rawY < loc[1] + list.height
    }

    private fun cancelChildren(e: MotionEvent) {
        val cancel = MotionEvent.obtain(e)
        cancel.action = MotionEvent.ACTION_CANCEL
        passingCancel = true
        super.dispatchTouchEvent(cancel)
        passingCancel = false
        cancel.recycle()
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
     * Запасной путь: если системная блокировка снова включена, уход с нашего экрана
     * без её снятия вернёт её поверх прежнего приложения.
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
        cancelHold()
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
            clearGlass(view)
            return
        }
        view.visibility = View.VISIBLE
        view.tag = choice
        when (choice) {
            LockController.BTN_TORCH -> paintTorchButton(view)
            LockController.BTN_NOTE -> {
                ensureGlass(view)
                view.setImageResource(R.drawable.ic_lock_note)
            }
            else -> {
                ensureGlass(view)
                val info = app.appList?.firstOrNull { it.pkg == choice } ?: installedApp(choice)
                if (info != null) app.icons.load(info, view) else view.visibility = View.GONE
            }
        }
        val fire = Runnable {
            holdFire = null
            Haptics.longPress(this)
            runChoice(choice)
        }
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelHold()
                    holdFire = fire
                    holdButton = v
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).start()
                    main.postDelayed(fire, 480)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    holdFire?.let { main.removeCallbacks(it) }
                    holdFire = null
                    holdButton = null
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    true
                }
                else -> true
            }
        }
    }

    /** Одно установленное приложение без полной загрузки списка. */
    private fun installedApp(pkg: String): AppInfo? {
        val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return null
        val component = launch.component ?: return null
        val label = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) {
            pkg
        }
        return AppInfo(pkg, component, label)
    }

    private fun paintTorch() {
        if (lockLeft.tag == LockController.BTN_TORCH && lockLeft.visibility == View.VISIBLE) paintTorchButton(lockLeft)
        if (lockRight.tag == LockController.BTN_TORCH && lockRight.visibility == View.VISIBLE) paintTorchButton(lockRight)
    }

    private fun paintTorchButton(view: ImageView) {
        if (Torch.on) {
            val density = resources.displayMetrics.density
            clearGlass(view)
            view.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xF2F5F5F7.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), 0x66FFFFFF)
            }
            view.setImageResource(R.drawable.ic_flashlight_on)
        } else {
            ensureGlass(view)
            view.setImageResource(R.drawable.ic_flashlight)
        }
    }

    /** Одно стекло на кнопку: повторная привязка не вешает новый слушатель фона. */
    private fun ensureGlass(view: ImageView) {
        if (view.background is GlassDrawable) return
        clearGlass(view)
        view.background = GlassDrawable.light(this, 32f)
    }

    private fun clearGlass(view: ImageView) {
        (view.background as? GlassDrawable)?.detach()
        view.background = null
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
                        Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_HOME)
                            .setPackage(packageName)
                            .putExtra(LockController.EXTRA_NOTE, true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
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

    private fun bindDate() {
        findViewById<TextView>(R.id.lock_date).text =
            SimpleDateFormat("EEEE, d MMMM", Locale("ru")).format(Date()).replaceFirstChar { it.titlecase(Locale("ru")) }
    }

    /**
     * Холодный старт может открыть блокировку раньше MainActivity: размер экрана, тон стекла и фон
     * тогда ещё не готовы. Слушатель MainActivity не трогаем.
     */
    @Suppress("DEPRECATION")
    private fun prepareGlass() {
        val prefs = app.layoutPrefs
        GlassDrawable.level = prefs.glassLevel
        GlassDrawable.tone = DayTone.tone(prefs.warmTone)
        val size = Point()
        windowManager.defaultDisplay.getRealSize(size)
        val turned = Backdrop.screenW != size.x || Backdrop.screenH != size.y
        Backdrop.screenW = size.x
        Backdrop.screenH = size.y
        val preset = WallPreset.byId(prefs.wallpaper) != null
        if (Backdrop.current == null || (preset && turned)) {
            app.loadBackdrop {
                if (!isDestroyed) invalidateGlass()
            }
        } else if (turned) {
            invalidateGlass()
        }
    }

    private fun invalidateGlass() {
        fun walk(v: View) {
            v.invalidate()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(window.decorView)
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
        StandByController.onChargeOverlay(true)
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
            StandByController.onChargeOverlay(false)
        }.start()
        clockBlock.animate().alpha(1f).setDuration(280).start()
    }

    fun showStandByLayer() {
        if (isFinishing) return
        shift.visibility = View.INVISIBLE
        standbyView?.show()
        applyStandByWindow()
        StandByController.markShowing(true)
    }

    fun hideStandByLayer(animate: Boolean) {
        val layer = standbyView
        if (layer == null || !layer.showing) {
            restoreLockWindow()
            shift.visibility = View.VISIBLE
            StandByController.markShowing(false)
            return
        }
        layer.hide(animate) {
            if (!isDestroyed) {
                restoreLockWindow()
                shift.visibility = View.VISIBLE
            }
            StandByController.markShowing(false)
        }
    }

    fun refreshStandByLook() {
        standbyView?.refreshLook()
    }

    private fun applyStandByWindow() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val lp = window.attributes
        lp.screenBrightness = 0.10f
        window.attributes = lp
    }

    private fun restoreLockWindow() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val lp = window.attributes
        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }

    @Suppress("DEPRECATION")
    private fun setupWindow() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        applyImmersive()
        if (standbyView?.showing == true) applyStandByWindow()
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
