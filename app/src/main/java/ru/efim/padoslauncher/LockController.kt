package ru.efim.padoslauncher

import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display

/**
 * Own lock screen. On API 27 [POWER_CONNECTED] reaches only the runtime receiver in [start]:
 * a manifest receiver does not get this implicit broadcast. The process is not pinned.
 *
 * [BYPASS] is a Secure setting for adb rollback only. Other apps cannot write it.
 */
object LockController {

    const val EXTRA_CHARGE = "charge"
    const val EXTRA_NOTE = "open_note"
    const val BTN_NONE = ""
    const val BTN_TORCH = "torch"
    const val BTN_NOTE = "note"
    const val BYPASS = "yalusi_lock_off"

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var locked = true
    private var chargeSleep = false
    private var touched = false
    private var wakeLock: PowerManager.WakeLock? = null
    /** elapsedRealtime of the last screen-on. Firmware may wake the screen before POWER_CONNECTED. */
    private var screenOnAt = 0L
    /** LockActivity создана и ещё не уничтожена. */
    var lockAlive = false
        private set
    /** LockActivity сейчас на переднем плане. */
    var lockOnTop = false
        private set
    /** Блокировку перекрыл другой экран: «Домой», «Обзор» или фокус MainActivity. */
    private var lockCovered = false
    private var launching = false
    private var launchGen = 0

    /** Lock screen refreshes time, weather and the player when the display comes back. */
    var onScreenOn: (() -> Unit)? = null
    var onDismiss: (() -> Unit)? = null

    private val sleep = Runnable {
        val ctx = app ?: return@Runnable
        chargeSleep = false
        releaseWake()
        if (touched || !locked || bypassed(ctx)) return@Runnable
        lockNow(ctx)
    }

    fun start(context: Context) {
        val ctx = context.applicationContext
        if (app != null) return
        app = ctx
        locked = !bypassed(ctx)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = onEvent(c, intent)
        }
        ctx.registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_POWER_CONNECTED)
        })
        ctx.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(BYPASS),
            false,
            object : ContentObserver(main) {
                override fun onChange(selfChange: Boolean) = applyBypass(ctx)
            },
        )
        // Смена состояния экрана приходит раньше ACTION_SCREEN_OFF, в том числе когда сверху чужое приложение.
        ctx.getSystemService(DisplayManager::class.java)?.registerDisplayListener(
            object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) = Unit
                override fun onDisplayRemoved(displayId: Int) = Unit
                override fun onDisplayChanged(displayId: Int) {
                    if (displayId != Display.DEFAULT_DISPLAY) return
                    val state = ctx.getSystemService(DisplayManager::class.java)
                        ?.getDisplay(displayId)?.state ?: return
                    if (state == Display.STATE_OFF || state == Display.STATE_DOZE ||
                        state == Display.STATE_DOZE_SUSPEND
                    ) {
                        lockForSleep(ctx)
                    }
                }
            },
            main,
        )
        // Процесс мог подняться, пока экран уже погашен: блокировка должна быть сверху до включения.
        val interactive = ctx.getSystemService(PowerManager::class.java)?.isInteractive == true
        if (!interactive && !bypassed(ctx)) show(ctx, charge = false)
    }

    fun onEvent(context: Context, intent: Intent) {
        start(context)
        val ctx = context.applicationContext
        when (intent.action) {
            Intent.ACTION_SCREEN_OFF -> {
                val interactive = ctx.getSystemService(PowerManager::class.java)?.isInteractive == true
                // Запоздавший SCREEN_OFF после уже начавшегося пробуждения не сбрасывает автогашение зарядки.
                if (!interactive) {
                    cancelSleep()
                    screenOnAt = 0L
                }
                if (!bypassed(ctx)) {
                    locked = true
                    // Уже держащую экран блокировку повторно не запускаем. Экран сами не включаем.
                    if (!lockHoldsScreen()) show(ctx, charge = false)
                }
            }
            Intent.ACTION_SCREEN_ON -> {
                screenOnAt = SystemClock.elapsedRealtime()
                // Запасной запуск, только если блокировки сверху нет.
                if (shouldShow(ctx) && !lockHoldsScreen()) show(ctx, charge = false)
                onScreenOn?.invoke()
            }
            Intent.ACTION_POWER_CONNECTED -> onPower(ctx)
        }
    }

    fun shouldShow(context: Context) = locked && !bypassed(context)

    fun unlocked() {
        locked = false
        screenOnAt = 0L
        cancelSleep()
    }

    fun onTouch() {
        StandByController.onLockTouch()
        if (!chargeSleep) return
        touched = true
        cancelSleep()
    }

    /** Turns the screen off when device admin is active. Used by the home double tap. */
    fun lockScreen(context: Context) = lockNow(context)

    /** Ставит нашу блокировку, не гася экран. Нужно, чтобы двойное касание сразу открыло ночные часы. */
    fun lockStayAwake(context: Context) {
        if (bypassed(context)) return
        locked = true
        show(context, charge = false)
    }

    fun markLock(alive: Boolean) {
        lockAlive = alive
        if (!alive) {
            lockOnTop = false
            lockCovered = false
            launching = false
        }
    }

    fun markLockFront(front: Boolean) {
        lockOnTop = front
        if (front) {
            lockCovered = false
            launching = false
        }
        StandByController.onLockFront(front)
    }

    fun markCovered() {
        lockCovered = true
        lockOnTop = false
    }

    /**
     * Блокировка уже сверху или ещё держит экран после гашения.
     * Существование LockActivity само по себе этого не значит: её мог перекрыть «Домой».
     */
    fun lockHoldsScreen() = lockOnTop || (lockAlive && !lockCovered)

    /** Сон: блокировка ставится сразу, экран не включается. */
    fun lockForSleep(context: Context) {
        if (bypassed(context)) return
        locked = true
        if (!lockHoldsScreen()) show(context, charge = false)
    }

    fun show(context: Context, charge: Boolean) {
        if (bypassed(context)) return
        locked = true
        // Повтор только если блокировка не сверху и новый запуск ещё не идёт. Зарядка обновляет уже показанный экран.
        if ((lockHoldsScreen() || launching) && !charge) return
        launching = true
        val gen = ++launchGen
        val intent = Intent(context, LockActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            .putExtra(EXTRA_CHARGE, charge)
        context.startActivity(intent)
        // Флаг не должен залипнуть, даже если LockActivity уже была создана и onCreate не повторится.
        main.postDelayed({ if (launchGen == gen) launching = false }, 1000)
    }

    fun requestAdmin(activity: android.app.Activity) {
        if (adminActive(activity)) return
        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin(activity))
            .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, activity.getString(R.string.lock_admin_explain))
        activity.startActivity(intent)
    }

    fun adminActive(context: Context): Boolean {
        val dpm = context.getSystemService(DevicePolicyManager::class.java) ?: return false
        return dpm.isAdminActive(admin(context))
    }

    fun bypassed(context: Context): Boolean = try {
        Settings.Secure.getInt(context.contentResolver, BYPASS, 0) == 1
    } catch (_: Exception) {
        false
    }

    private fun applyBypass(ctx: Context) {
        if (bypassed(ctx)) {
            locked = false
            cancelSleep()
            onDismiss?.invoke()
        } else {
            locked = true
            val interactive = ctx.getSystemService(PowerManager::class.java)?.isInteractive == true
            if (interactive) show(ctx, charge = false)
        }
    }

    private fun onPower(ctx: Context) {
        if (bypassed(ctx)) return
        val interactive = ctx.getSystemService(PowerManager::class.java)?.isInteractive == true
        val recentOn = screenOnAt != 0L && SystemClock.elapsedRealtime() - screenOnAt < CHARGE_WAKE_MS
        // Cable into a sleeping tablet: the firmware may already have lit the screen.
        if (!interactive || locked) {
            wake(ctx)
            show(ctx, charge = true)
            // Ночные часы сами держат экран после паузы, поэтому короткое автогашение зарядки им не мешает.
            if ((!interactive || recentOn) && !standbyArmed(ctx)) armSleep()
        }
    }

    private fun armSleep() {
        chargeSleep = true
        touched = false
        main.removeCallbacks(sleep)
        main.postDelayed(sleep, SLEEP_MS)
    }

    private fun cancelSleep() {
        chargeSleep = false
        main.removeCallbacks(sleep)
        releaseWake()
    }

    private fun wake(ctx: Context) {
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return
        releaseWake()
        @Suppress("DEPRECATION")
        val lock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
            "yalusi:charge",
        )
        lock.setReferenceCounted(false)
        lock.acquire(8_000)
        wakeLock = lock
    }

    private fun releaseWake() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun lockNow(ctx: Context) {
        if (!adminActive(ctx)) return
        try {
            ctx.getSystemService(DevicePolicyManager::class.java)?.lockNow()
        } catch (_: Exception) {
        }
    }

    private fun standbyArmed(ctx: Context) =
        (ctx.applicationContext as PadOSApp).layoutPrefs.standbyCharge

    private fun admin(context: Context) = ComponentName(context, LockAdminReceiver::class.java)

    private const val SLEEP_MS = 5500L
    private const val CHARGE_WAKE_MS = 4000L
}
