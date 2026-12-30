package ru.efim.padoslauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

/**
 * Night clocks. They open as a layer on our lock screen after a still pause,
 * or at once after sleep or a double tap when the toggle is on.
 * They never cover another app during ordinary use.
 */
object StandByController {

    private const val IDLE_MS = 8_000L
    private const val WAKE_RETRY_MS = 80L
    private const val WAKE_TRIES = 60

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var host: LockActivity? = null
    private var lockFront = false
    private var chargeOverlay = false
    private var showing = false
    /** Часы должны остаться на экране, в том числе после пересоздания LockActivity. */
    private var clocksWanted = false
    /** Сон начался на ночных часах: экран должен остаться выключенным. */
    private var stayOff = false
    /** Идёт пробуждение в часы: запоздавший SCREEN_OFF этого сна их не закрывает. */
    private var waking = false
    private var wakeTries = 0
    private var wakeLock: PowerManager.WakeLock? = null

    private val arm = Runnable { openIfReady() }
    private val wakeToClocks = object : Runnable {
        override fun run() = wakeWhenLockReady()
    }

    fun start(context: Context) {
        val ctx = context.applicationContext
        if (app != null) return
        app = ctx
        ctx.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> onScreenOff()
                    Intent.ACTION_SCREEN_ON -> onScreenOn()
                }
            }
        }, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        })
    }

    fun attach(activity: LockActivity) {
        host = activity
        val ctx = app ?: return
        // Слой на погашенном экране снимает WakeLock слишком рано: сначала дождаться пробуждения.
        if (clocksWanted && showingWanted() && interactive(ctx)) activity.showStandByLayer()
    }

    fun detach(activity: LockActivity, keep: Boolean) {
        if (host !== activity) return
        host = null
        if (!keep) {
            clocksWanted = false
            showing = false
            cancelArm()
        }
    }

    fun onLockFront(front: Boolean) {
        lockFront = front
        if (front) maybeArm() else if (!showing) cancelArm()
    }

    fun onLockTouch() {
        if (showing) return
        maybeArm()
    }

    fun onChargeOverlay(showingCharge: Boolean) {
        chargeOverlay = showingCharge
        if (showingCharge) cancelArm() else maybeArm()
    }

    fun onSettingChanged() {
        val ctx = app ?: return
        if (!prefs(ctx).standbyCharge) {
            cancelWake()
            cancelArm()
            hideLayer(animate = false)
        } else {
            maybeArm()
        }
        host?.refreshStandByLook()
    }

    fun markShowing(on: Boolean) {
        showing = on
        if (on) {
            clocksWanted = true
            cancelArm()
            val ctx = app
            if (ctx != null && interactive(ctx)) {
                waking = false
                releaseWake()
            }
        } else if (!clocksWanted) {
            maybeArm()
        }
    }

    /** Двойное касание при включённых часах: блокировка и сразу слой часов, экран не гаснет. */
    fun openFromGesture(context: Context) {
        val ctx = context.applicationContext
        if (!prefs(ctx).standbyCharge || LockController.bypassed(ctx)) return
        stayOff = false
        cancelWake()
        cancelArm()
        clocksWanted = true
        LockController.lockStayAwake(ctx)
        showLayer()
    }

    fun leaveFromTouch() {
        hideLayer(animate = true)
    }

    fun dismiss() {
        hideLayer(animate = false)
    }

    private fun onScreenOff() {
        val ctx = app ?: return
        if (waking) return
        val fromClocks = showing || clocksWanted
        cancelWake()
        hideLayer(animate = false)
        if (!prefs(ctx).standbyCharge || LockController.bypassed(ctx)) {
            stayOff = false
            return
        }
        if (fromClocks) {
            stayOff = true
            return
        }
        stayOff = false
        waking = true
        clocksWanted = true
        wakeTries = 0
        main.post(wakeToClocks)
    }

    private fun onScreenOn() {
        stayOff = false
        if (waking) {
            wakeWhenLockReady()
            return
        }
        maybeArm()
    }

    private fun wakeWhenLockReady() {
        val ctx = app ?: return
        if (!waking || stayOff || !prefs(ctx).standbyCharge || LockController.bypassed(ctx)) {
            cancelWake()
            if (!stayOff) clocksWanted = false
            return
        }
        if (!LockController.lockHoldsScreen()) {
            LockController.lockForSleep(ctx)
            retryWake()
            return
        }
        if (!interactive(ctx)) wake(ctx)
        if (!interactive(ctx)) {
            retryWake()
            return
        }
        showLayer()
        waking = false
        releaseWake()
    }

    private fun retryWake() {
        if (wakeTries++ < WAKE_TRIES) main.postDelayed(wakeToClocks, WAKE_RETRY_MS)
        else {
            clocksWanted = false
            cancelWake()
            hideLayer(animate = false)
        }
    }

    private fun maybeArm() {
        cancelArm()
        val ctx = app ?: return
        if (!interactive(ctx) || !ready(ctx)) return
        main.postDelayed(arm, IDLE_MS)
    }

    private fun openIfReady() {
        val ctx = app ?: return
        if (!ready(ctx) || showing) return
        // Погашенный экран часы сами не открывают: после SCREEN_ON пауза начнётся заново.
        if (!interactive(ctx)) return
        clocksWanted = true
        showLayer()
    }

    private fun showLayer() {
        val ctx = app ?: return
        if (!interactive(ctx)) return
        val activity = host
        if (activity == null || activity.isFinishing) return
        activity.showStandByLayer()
    }

    private fun hideLayer(animate: Boolean) {
        clocksWanted = false
        val activity = host
        if (activity != null && !activity.isDestroyed) {
            activity.hideStandByLayer(animate)
        } else {
            showing = false
        }
    }

    private fun showingWanted() = clocksWanted && !stayOff

    private fun wake(ctx: Context) {
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return
        releaseWake()
        @Suppress("DEPRECATION")
        val lock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
            "yalusi:standby",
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

    private fun cancelWake() {
        waking = false
        wakeTries = 0
        main.removeCallbacks(wakeToClocks)
        releaseWake()
    }

    private fun interactive(ctx: Context) =
        ctx.getSystemService(PowerManager::class.java)?.isInteractive == true

    private fun ready(ctx: Context): Boolean {
        if (!prefs(ctx).standbyCharge) return false
        if (!lockFront || chargeOverlay || showing) return false
        return LockController.lockOnTop && LockController.shouldShow(ctx)
    }

    private fun cancelArm() = main.removeCallbacks(arm)

    private fun prefs(ctx: Context) = (ctx.applicationContext as PadOSApp).layoutPrefs
}
