package ru.efim.padoslauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Manifest receiver: [Intent.ACTION_POWER_CONNECTED] is allowed while the screen is off. */
class LockPowerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_POWER_CONNECTED) LockController.onEvent(context, intent)
    }
}
