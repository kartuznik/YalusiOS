package ru.efim.padoslauncher

import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings

/**
 * Own lock screen. Screen events are runtime-only on API 27; [POWER_CONNECTED] also arrives
 * from the manifest so a sleeping tablet can wake. The process is not pinned.
 */
object LockController {

    const val EXTRA_CHARGE = "charge"
    const val EXTRA_NOTE = "open_note"
    const val BTN_NONE = ""
    const val BTN_TORCH = "torch"
    const val BTN_NOTE = "note"

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var screenReceiver: BroadcastReceiver? = null
    private var locked = true
    private var chargeSleep = false
    private var touched = false
    private var wakeLock: PowerManager.WakeLock? = null

    private val sleep = Runnable {
        val ctx = app ?: return@Runnable
        chargeSleep = false
        releaseWake()
        if (touched || !locked || !prefs(ctx).lockEnabled) return@Runnable
        lockNow(ctx)
    }

    fun start(context: Context) {
        val ctx = context.applicationContext
        if (app != null) return
        app = ctx
        locked = prefs(ctx).lockEnabled
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = onEvent(c, intent)
        }
        screenReceiver = receiver
        ctx.registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_POWER_CONNECTED)
        })
    }

    fun onEvent(context: Context, intent: Intent) {
        start(context)
        val ctx = context.applicationContext
        when (intent.action) {
            Intent.ACTION_SCREEN_OFF -> {
                cancelSleep()
                if (prefs(ctx).lockEnabled) locked = true
            }
            Intent.ACTION_SCREEN_ON -> if (shouldShow(ctx)) show(ctx, charge = false)
            Intent.ACTION_POWER_CONNECTED -> onPower(ctx)
        }
    }

    fun shouldShow(context: Context) = prefs(context).lockEnabled && locked

    fun unlocked() {
        locked = false
        cancelSleep()
    }

    fun noteShown(context: Context) {
        val p = prefs(context)
        if (p.lockEnabled) p.applySystemSwipe(context, disable = true)
    }

    fun onTouch() {
        if (!chargeSleep) return
        touched = true
        cancelSleep()
    }

    fun show(context: Context, charge: Boolean) {
        if (!prefs(context).lockEnabled) return
        locked = true
        val intent = Intent(context, LockActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            .putExtra(EXTRA_CHARGE, charge)
        context.startActivity(intent)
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

    private fun onPower(ctx: Context) {
        if (!prefs(ctx).lockEnabled) return
        val interactive = ctx.getSystemService(PowerManager::class.java)?.isInteractive == true
        // Cable into a sleeping tablet: the firmware wakes the screen, we show the lock and the ring.
        if (!interactive || locked) {
            wake(ctx)
            show(ctx, charge = true)
            if (!interactive) armSleep()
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

    private fun admin(context: Context) = ComponentName(context, LockAdminReceiver::class.java)

    private fun prefs(context: Context) = (context.applicationContext as PadOSApp).layoutPrefs

    private const val SLEEP_MS = 5500L
}
